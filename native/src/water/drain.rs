//! Reservoir solver. Each wet column occupies [bed, top) above the sill.
//! Adjacent columns need a shared water level to exchange volume. The Java world owns the blocks, and checks the chosen path
//! again before moving a unit. The queue lives in the same direct buffer.
const WIDTH: usize = 129;
const N: usize = WIDTH * WIDTH;
const INTAKE: usize = N / 2;

fn plan(data: &mut [f32]) -> Option<usize> {
    let (meta, planes) = data.split_at_mut(4);
    let (top, planes) = planes.split_at_mut(N);
    let (bed, planes) = planes.split_at_mut(N);
    let (parent, queue) = planes.split_at_mut(N);
    if top[INTAKE] <= bed[INTAKE] {
        return None;
    }
    parent.fill(-1.);
    parent[INTAKE] = INTAKE as f32;
    queue[0] = INTAKE as f32;
    let (mut front, mut end, mut best) = (0, 1, INTAKE);
    while front < end {
        let i = queue[front] as usize;
        front += 1;
        // Level off high columns first. Consume the last layer from
        // leaves towards the outlet so the remaining lake stays connected.
        if top[i] >= top[best] {
            best = i;
        }
        let x = i % WIDTH;
        for (next, valid) in [
            (i.wrapping_sub(WIDTH), i >= WIDTH),
            (i + WIDTH, i < N - WIDTH),
            (i.wrapping_sub(1), x > 0),
            (i + 1, x + 1 < WIDTH),
        ] {
            if valid && parent[next] < 0. && top[next].min(top[i]) > bed[next].max(bed[i]) {
                parent[next] = i as f32;
                queue[end] = next as f32;
                end += 1;
            }
        }
    }
    // Torricelli discharge through a one-block orifice, Cd = 0.62.
    // Fractional volume accumulates until an entire source can move.
    let head = (top[best] - meta[1]).max(0.);
    meta[0] = (meta[0] + 0.05 * 0.62 * (19.62 * head).sqrt()).min(2.);
    meta[2] = end as f32;
    meta[3] = best as f32;
    Some(best)
}

#[no_mangle]
pub extern "system" fn Java_physicsbruhh_sim_NativeDrain_nPlan(
    env: super::JNIEnv,
    _: super::JClass,
    data: super::JByteBuffer,
) -> super::jint {
    super::guard(|| unsafe {
        let a = super::floats(&env, &data)?.get_mut(..4 + 4 * N)?;
        Some(plan(a).map_or(-1, |i| i as i32))
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn head_controls_rate_and_dry_sills_isolate_reservoirs() {
        let mut a = vec![0.; 4 + 4 * N];
        a[4 + INTAKE] = 1.;
        a[4 + INTAKE + 1] = 4.;
        a[4 + INTAKE + 3] = 50.;
        assert_eq!(plan(&mut a), Some(INTAKE + 1));
        assert_eq!(a[2], 2.);
        let q = a[0];
        a[0] = 0.;
        a[1] = 3.;
        plan(&mut a);
        assert!((a[0] * 2. - q).abs() < 0.0001);
        a[1] = 4.;
        a[0] = 0.;
        plan(&mut a);
        assert_eq!(a[0], 0.);
    }
    #[test]
    fn step_in_bed_connects_only_while_submerged() {
        let mut a = vec![0.; 4 + 4 * N];
        a[4 + INTAKE..4 + INTAKE + 3].copy_from_slice(&[4., 4., 5.]);
        a[4 + N + INTAKE + 1] = 2.;
        assert_eq!(plan(&mut a), Some(INTAKE + 2));
        // A pocket behind a now-exposed ledge stays trapped.
        a[4 + INTAKE + 1] = 2.;
        assert_eq!(plan(&mut a), Some(INTAKE));
        assert_eq!(a[2], 1.);
    }

    #[test]
    fn empty_from_highest_connected_column_and_keep_the_outlet_until_last() {
        let mut a = vec![0.; 4 + 4 * N];
        for i in 0..40 {
            a[4 + INTAKE + i] = 2.;
        }
        for _ in 0..79 {
            let donor = plan(&mut a).unwrap();
            a[4 + donor] -= 1.;
            assert!(a[4 + INTAKE] >= 1.);
        }
        assert_eq!(plan(&mut a), Some(INTAKE));
    }
}
