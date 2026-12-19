//! Server-side, one metre per column. Bed elevation is relative to the still surface.
//! Four conservative substeps per game tick. Hydrostatic reconstruction keeps a lake
//! at rest even at stepped shores. Shared face fluxes cannot create water at a front.
use super::{floats, guard, jint, JByteBuffer, JClass, JNIEnv};

const N: usize = 49;
const G: f32 = 9.81;
const DT: f32 = 0.0125;
type Cell = [f32; 8]; // bed, h, hu, hv, next h, next hu, next hv, largest head at the bank

fn start(cells: &mut [Cell], radius: f32, amplitude: f32, dx: f32, dz: f32, vortex: bool) {
    for (i, c) in cells.iter_mut().enumerate() {
        let h = c[1];
        if h <= 0.0 {
            continue;
        }
        let x = (i % N) as f32 - (N / 2) as f32;
        let z = (i / N) as f32 - (N / 2) as f32;
        if vortex {
            let r = x.hypot(z) / radius;
            let f = (2.0 - 2.0 * r).clamp(0.0, 1.0);
            let scale = 0.19 * radius;
            let k = h * f * 2.0 * amplitude / (scale * (1.0 + (r / 0.19).powi(2)));
            // Finite-core swirl with radial entrainment. c[7] carries the downdraft.
            c[2] = -k * z - 0.8 * k.abs() * x;
            c[3] = k * x - 0.8 * k.abs() * z;
            c[7] = f * amplitude.abs() / (1.0 + (r / 0.34).powi(2));
        } else {
            let along = (x * dx + z * dz) / (1.6 + 0.16 * radius);
            let across = ((x * dz - z * dx).abs() / radius).min(1.0);
            let extra = amplitude * (-along * along).exp() * (1.0 - across.powi(6));
            c[1] += extra;
            let q = c[1] * 2.0 * ((G * c[1]).sqrt() - (G * h).sqrt());
            c[2] = q * dx;
            c[3] = q * dz;
        }
    }
}

#[inline(always)]
fn face(a: &mut Cell, b: &mut Cell, axis: usize) {
    if a[1] + b[1] <= 0.0 {
        return;
    }
    let cross = 5 - axis;
    let bed = a[0].max(b[0]);
    let ha = (a[1] + a[0] - bed).max(0.0);
    let hb = (b[1] + b[0] - bed).max(0.0);
    let ia = 1.0 / a[1].max(0.001);
    let ib = 1.0 / b[1].max(0.001);
    let u = a[axis] * ia;
    let v = b[axis] * ib;
    // Stagnation head at the windward face, including a completely dry step.
    if u > 0.0 && a[1] > 0.08 {
        b[7] = b[7].max(a[0] + a[1] + a[1].min(1.0) * u * u / (2.0 * G));
    }
    if v < 0.0 && b[1] > 0.08 {
        a[7] = a[7].max(b[0] + b[1] + b[1].min(1.0) * v * v / (2.0 * G));
    }
    let speed = (u.abs() + (G * ha).sqrt()).max(v.abs() + (G * hb).sqrt());
    let left = 0.5 * DT * ha * (u + speed);
    let right = 0.5 * DT * hb * (v - speed);
    let mass = left + right;
    let normal = left * u + right * v + 0.25 * DT * G * (ha * ha + hb * hb);
    let transverse = left * a[cross] * ia + right * b[cross] * ib;
    a[4] -= mass;
    b[4] += mass;
    a[axis + 3] -= normal - 0.5 * DT * G * ha * ha;
    b[axis + 3] += normal - 0.5 * DT * G * hb * hb;
    a[cross + 3] -= transverse;
    b[cross + 3] += transverse;
}

fn tick(cells: &mut [Cell]) {
    for c in cells.iter_mut() {
        c[7] = 0.0;
    }
    for _ in 0..4 {
        for c in cells.iter_mut() {
            c[4] = c[1];
            c[5] = c[2];
            c[6] = c[3];
        }
        for i in 1..cells.len() {
            let (prev, tail) = cells.split_at_mut(i);
            if i % N != 0 {
                face(&mut prev[i - 1], &mut tail[0], 2);
            }
            if i >= N {
                face(&mut prev[i - N], &mut tail[0], 3);
            }
        }
        for c in cells.iter_mut() {
            let h = c[4].max(0.0);
            c[1] = h;
            // Limit velocity only, never depth, including at the wet/dry contact.
            let k = if h < 0.001 {
                0.0
            } else {
                let drag = 1.0 / (1.0 + DT * (0.12 + 0.24 / h));
                drag.min(11.0 * h / c[5].hypot(c[6]).max(1e-6))
            };
            c[2] = c[5] * k;
            c[3] = c[6] * k;
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_physicsbruhh_sim_NativeFlood_nStep(
    env: JNIEnv,
    _: JClass,
    grid: JByteBuffer,
    mode: jint,
    r: f32,
    p: f32,
    x: f32,
    z: f32,
) -> jint {
    guard(|| unsafe {
        let raw = floats(&env, &grid)?.get_mut(..N * N * 8)?;
        let cells = std::slice::from_raw_parts_mut(raw.as_mut_ptr().cast::<Cell>(), N * N);
        match mode {
            0 => tick(cells),
            1 | 2 => start(cells, r, p, x, z, mode == 2),
            _ => return None,
        }
        Some(0)
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    fn coast() -> Vec<Cell> {
        (0..N * N)
            .map(|i| {
                let mut c = [0.0f32; 8];
                c[0] = if i % N > 27 {
                    1.0
                } else if i % N < 16 {
                    -2.0
                } else {
                    -4.0
                };
                c[1] = (-c[0]).max(0.0);
                c
            })
            .collect()
    }
    #[test]
    fn lake_at_rest() {
        let mut a = coast();
        let b = a.clone();
        for _ in 0..10 {
            tick(&mut a);
        }
        for (c, d) in a.iter().zip(b) {
            assert!((c[1] - d[1]).abs() < 1e-5 && c[2].abs() < 1e-5 && c[3].abs() < 1e-5);
        }
    }
    #[test]
    fn runs_up_beach_and_conserves_mass() {
        let mut a = coast();
        start(&mut a, 9.0, 5.0, 1.0, 0.0, false);
        let mass = |a: &[Cell]| a.iter().map(|c| c[1] as f64).sum::<f64>();
        let m = mass(&a);
        let mut high = 0.0f32;
        for _ in 0..90 {
            tick(&mut a);
            high = high.max(a[24 * N + 31][1]);
            assert!(a
                .iter()
                .all(|c| c[1] >= 0.0 && c.iter().all(|v| v.is_finite())));
        }
        assert!(high > 0.5, "{high}");
        assert!((m - mass(&a)).abs() < 0.01);
    }
    #[test]
    fn wall_reflects() {
        let mut a = coast();
        for row in a.chunks_mut(N) {
            row[28][0] = 16.0;
        }
        start(&mut a, 11.0, 6.0, 1.0, 0.0, false);
        for _ in 0..60 {
            tick(&mut a);
        }
        assert!(a.iter().enumerate().all(|(i, c)| i % N < 28 || c[1] == 0.0));
    }
    #[test]
    fn reversal_keeps_suction() {
        let mut a = coast();
        let mut b = a.clone();
        start(&mut a, 8.0, 3.8, 0.0, 0.0, true);
        start(&mut b, 8.0, -3.8, 0.0, 0.0, true);
        let i = 24 * N + 2 + 24;
        assert!(a[i][2] < 0.0 && a[i][2] == b[i][2] && a[i][3] == -b[i][3] && a[i][7] > 0.0);
    }
}
