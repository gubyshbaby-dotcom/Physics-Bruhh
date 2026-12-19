//! Analytic deep-water modes shared with water_frame.glsl. Deltas from
//! the centre are small even at the world border. No render readback.
use std::f32::consts::TAU;

fn height(x: f32, z: f32, t: f32, sea: f32, silt: f32, wind: f32) -> f32 {
    let k = TAU / 1024.;
    let phase = |i: f32, j: f32, f: f32| ((i * x + j * z) * k - f * t * (TAU / 6553.6)).sin();
    let mut h = 0.;
    for (i, j, f, a, b) in [
        (110., 41., 2775., 0.012, 0.113),
        (53., 169., 3411., 0.008, 0.066),
        (256., 105., 4214., 0.019, 0.046),
        (-187., 430., 5539., 0.008, 0.025),
    ] {
        let s = phase(i, j, f);
        h += (a + (b - a) * sea) * (s + 0.31 * (s * s - 0.5));
    }
    h *= 1. - 0.84 * silt;
    h += (0.012 * phase(584., 268., 6488.)
        + 0.008 * phase(814., -332., 7583.)
        + 0.005 * phase(375., 1085., 8668.))
        * (0.32 + 0.68 * sea)
        * (1. - 0.77 * silt);
    h + wind
        * (0.14 + 0.86 * sea)
        * (1. - 0.85 * silt)
        * (0.61 * phase(56., 19., 1969.)
            + 0.31 * phase(85., -57., 2586.)
            + 0.18 * phase(-38., 141., 3091.))
}

// Four waterplane probes at bow, stern and across the beam. Output:
// mean elevation, pitch, roll, and horizontal pressure gradient.
fn hull(a: &mut [f32]) {
    let (x, z, t, yaw) = (a[0], a[1], a[2], a[3]);
    let (sin, cos) = yaw.sin_cos();
    let sample = |along: f32, side: f32| {
        height(
            x - along * sin + side * cos,
            z + along * cos + side * sin,
            t,
            a[4],
            a[5],
            a[6],
        )
    };
    let (bow, stern, left, right) = (
        sample(0.82, 0.),
        sample(-0.82, 0.),
        sample(0., 0.56),
        sample(0., -0.56),
    );
    let pitch = (bow - stern) / 1.64;
    let roll = (right - left) / 1.12;
    a[..5].copy_from_slice(&[
        (bow + stern + left + right) * 0.25,
        pitch.atan(),
        roll.atan(),
        pitch * sin + roll * cos,
        -pitch * cos + roll * sin,
    ]);
}

#[no_mangle]
pub extern "system" fn Java_physicsbruhh_sim_NativeWater_nHull(
    env: super::JNIEnv,
    _: super::JClass,
    data: super::JByteBuffer,
) -> super::jint {
    super::guard(|| unsafe {
        let a = super::floats(&env, &data)?.get_mut(..7)?;
        hull(a);
        Some(0)
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn storms_raise_variance_and_hull_follows_wave_direction() {
        let mut energy = [0.; 2];
        for i in 0..200 {
            let time = i as f32 * 0.19;
            for (index, e) in energy.iter_mut().enumerate() {
                let mut a = [3., 14., time, 0., 1., 0., index as f32];
                let mut reverse = a;
                reverse[3] = TAU * 0.5;
                hull(&mut a);
                hull(&mut reverse);
                assert!((a[1] + reverse[1]).abs() < 0.0001 && (a[2] + reverse[2]).abs() < 0.0001);
                assert!((a[3] - reverse[3]).abs() < 0.0001);
                *e += a[0] * a[0];
            }
        }
        assert!(energy[1] > energy[0] * 5.);
    }
}
