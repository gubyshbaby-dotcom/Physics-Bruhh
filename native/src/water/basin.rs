//! Finite-volume receiving water. A cell holds 1 m³. Integer transfers are
//! shared by both sides of each face, including across chunk boundaries.
//! The caller supplies only awake cells and a one-cell halo. Missing faces
//! are walls. Depth lives in the world, velocity is a transient in m/s.
use super::{bytes, guard, jint, JByteBuffer, JClass, JNIEnv};

pub(super) const FULL: i32 = 128;
const DT: f32 = 0.05;
const G: f32 = 9.81;
const STRIDE: usize = 10;
// depth, below, above, west, east, north, south, vx, vz, incoming normal momentum
type Row = [i32; STRIDE];

fn depth(rows: &[Row], index: i32) -> i32 {
    if index < 0 {
        0
    } else {
        rows[index as usize][0]
    }
}

fn step(rows: &mut [Row]) {
    // Drop into available space before applying horizontal pressure.
    // Use old depths for all donors so a falling front moves at most one
    // cell per step, even in a tall empty shaft.
    let mut next: Vec<i32> = rows.iter().map(|r| r[0]).collect();
    let mut velocity = vec![[0.0; 2]; rows.len()];
    let mut budget = next.clone();
    for (i, r) in rows.iter().enumerate() {
        let below = r[1];
        if below < 0 || r[0] == 0 {
            continue;
        }
        let j = below as usize;
        let fall = r[0].min(FULL - rows[j][0]);
        next[i] -= fall;
        next[j] += fall;
        budget[i] -= fall;
    }
    for (i, r) in rows.iter().enumerate() {
        if budget[i] == 0 {
            continue;
        }
        let h = budget[i] as f32 / FULL as f32;
        let eta = budget[i] + depth(rows, r[2]);
        for axis in 0..2 {
            let surface = |j: i32| {
                if j < 0 {
                    eta
                } else {
                    let n = rows[j as usize];
                    n[0] + depth(rows, n[2])
                }
            };
            let diff = surface(r[3 + 2 * axis]) - surface(r[4 + 2 * axis]);
            let old = f32::from_bits(r[7 + axis] as u32);
            let u = (old + 0.5 * G * DT * diff as f32 / FULL as f32) / (1. + DT * (1.9 + 0.22 / h));
            velocity[i][axis] = u.clamp(-6., 6.);
        }
    }
    // Visit each pair once. Upwind momentum transports water downstream,
    // a gravity wave carries disturbances into dry cells. Limit each flux
    // by remaining donor mass and receiver space. Never reuse new inflow.
    for (i, r) in rows.iter().enumerate() {
        for axis in 0..2 {
            let index = r[4 + 2 * axis];
            if index < 0 {
                continue;
            }
            let j = index as usize;
            let (a, b) = (r[0], rows[j][0]);
            let diff = a - b;
            let u = velocity[i][axis].max(0.) * a as f32 + velocity[j][axis].min(0.) * b as f32;
            let wave = (G * a.max(b) as f32 / FULL as f32).sqrt();
            // The bed redirects a fraction of the incoming vertical
            // momentum into a radial wall jet. Opposing impacts cancel.
            // Each open face receives its share, a wall reflects its own.
            let radial = |cell: &Row| {
                (0.4 * DT * f32::from_bits(cell[9] as u32)).clamp(0., 0.22 * cell[0] as f32)
            };
            let q =
                (DT * (u + 0.5 * wave * diff as f32) + radial(r) - radial(&rows[j])).round() as i32;
            // Do not trap a shallow front in a rounding dead zone.
            let flux = if q == 0 && diff.abs() >= 2 {
                diff.signum()
            } else {
                q
            };
            if flux == 0 {
                continue;
            }
            let (src, dst) = if flux > 0 { (i, j) } else { (j, i) };
            let limit = if q == 0 {
                (next[src] - next[dst]).max(0) / 2
            } else {
                flux.abs()
            };
            let send = flux.abs().min(limit).min(budget[src]).min(FULL - next[dst]);
            next[src] -= send;
            next[dst] += send;
            budget[src] -= send;
        }
    }
    // A one-quantum stair on either side of a wet cell still has
    // a resolvable pressure gradient across it. Pass a single quantum
    // through both faces. This reduces the head difference monotonically.
    for (i, row) in rows.iter().enumerate() {
        if row[0] == 0 || next[i] == 0 {
            continue;
        }
        for axis in 0..2 {
            let (a, b) = (row[3 + 2 * axis], row[4 + 2 * axis]);
            if a < 0 || b < 0 {
                continue;
            }
            let (a, b) = (a as usize, b as usize);
            let (hi, lo) = if next[a] > next[b] { (a, b) } else { (b, a) };
            if budget[hi] > 0 && next[hi] == next[i] + 1 && next[lo] + 1 == next[i] {
                next[hi] -= 1;
                budget[hi] -= 1;
                next[lo] += 1;
            }
        }
    }
    for (i, row) in rows.iter_mut().enumerate() {
        row[0] = next[i];
        row[9] = 0;
        for axis in 0..2 {
            let u = velocity[i][axis];
            row[7 + axis] = if next[i] == 0 || u.abs() < 0.02 {
                0
            } else {
                u.to_bits() as i32
            };
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_physicsbruhh_sim_NativeBasin_nStep(
    env: JNIEnv,
    _: JClass,
    buffer: JByteBuffer,
    count: jint,
) -> jint {
    guard(|| unsafe {
        let bytes = bytes(&env, &buffer)?;
        if count <= 0
            || bytes.as_ptr().align_offset(4) != 0
            || count as usize > bytes.len() / std::mem::size_of::<Row>()
        {
            return None;
        }
        let rows = std::slice::from_raw_parts_mut(bytes.as_mut_ptr().cast::<Row>(), count as usize);
        for row in rows.iter() {
            if !(0..=FULL).contains(&row[0]) || row[1..7].iter().any(|&v| v < -1 || v >= count) {
                return None;
            }
        }
        step(rows);
        Some(0)
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    fn basin(w: usize, d: usize) -> Vec<Row> {
        (0..w * d)
            .map(|p| {
                let (x, z, i) = (p % w, p / w, p as i32);
                [
                    0,
                    -1,
                    -1,
                    if x == 0 { -1 } else { i - 1 },
                    if x + 1 == w { -1 } else { i + 1 },
                    if z == 0 { -1 } else { i - w as i32 },
                    if z + 1 == d { -1 } else { i + w as i32 },
                    0,
                    0,
                    0,
                ]
            })
            .collect()
    }
    fn check(rows: &[Row], volume: i32) {
        assert!(rows.iter().all(|r| (0..=FULL).contains(&r[0])));
        assert_eq!(rows.iter().map(|r| r[0]).sum::<i32>(), volume);
    }
    #[test]
    fn falling_front_and_a_sealed_wall() {
        let mut rows = basin(1, 3);
        rows[0][0] = 98;
        rows[0][1] = 1;
        rows[1][1] = 2;
        rows[0][6] = -1;
        rows[1][6] = -1;
        step(&mut rows);
        assert_eq!(rows[1][0], 98);
        step(&mut rows);
        assert_eq!(rows[2][0], 98);
        check(&rows, 98);
    }
    #[test]
    fn impact_redirects_water_and_respects_the_bank() {
        let mut rows = basin(3, 3);
        for row in &mut rows {
            row[0] = 64;
        }
        rows[4][9] = (32f32 * 10.).to_bits() as i32;
        rows[4][3] = -1;
        rows[3][4] = -1;
        step(&mut rows);
        check(&rows, 9 * 64);
        assert!(rows[4][0] < 64 && rows[4][9] == 0);
        assert!(rows[1][0] > 64 && rows[1][0] == rows[5][0] && rows[5][0] == rows[7][0]);
        assert_eq!(rows[3][0], 64);
    }
    #[test]
    fn jet_momentum_and_level_rest() {
        let mut rows = basin(13, 7);
        rows[45][0] = FULL;
        rows[45][7] = 5f32.to_bits() as i32;
        step(&mut rows);
        assert!(rows[46][0] > rows[44][0] && rows[44][0] > 0);
        for _ in 0..240 {
            step(&mut rows);
            check(&rows, FULL);
        }
        assert!(rows[45][0] <= 4);
        for r in &mut rows {
            r[0] = 73;
        }
        step(&mut rows);
        assert!(rows.iter().all(|r| r[0] == 73));
    }
    #[test]
    fn deepening_pool_conserves_each_partial_parcel() {
        let mut rows = basin(13, 7);
        let mut mass = 0;
        for _ in 0..300 {
            let add = 17.min(FULL - rows[45][0]);
            mass += add;
            rows[45][0] += add;
            step(&mut rows);
            check(&rows, mass);
        }
        for _ in 0..200 {
            step(&mut rows);
            check(&rows, mass);
        }
        let range =
            rows.iter().map(|r| r[0]).max().unwrap() - rows.iter().map(|r| r[0]).min().unwrap();
        assert!(range <= 8, "level range {range}");
    }
}
