//! Water uses the same native library as goo and gas. No callbacks into the
//! game while the solvers run. The Java owner confines a handle to one thread.
mod basin;
mod drain;
mod flip;
mod flood;
mod jets;
mod mesh;
mod plants;
mod sea;
mod waves;
use jni::objects::{JByteBuffer, JClass};
use jni::sys::{jboolean, jint, jlong};
use jni::JNIEnv;
use std::panic::{catch_unwind, AssertUnwindSafe};

#[derive(Default)]
struct Water {
    waves: waves::Waves,
    plants: plants::Plants,
    jets: Option<jets::Jets>,
}

fn guard(run: impl FnOnce() -> Option<jint>) -> jint {
    catch_unwind(AssertUnwindSafe(run))
        .ok()
        .flatten()
        .unwrap_or(-9999)
}
unsafe fn world<'a>(h: jlong) -> Option<&'a mut Water> {
    (h as *mut Water).as_mut()
}
unsafe fn bytes<'a>(env: &JNIEnv, b: &JByteBuffer) -> Option<&'a mut [u8]> {
    let p = env.get_direct_buffer_address(b).ok()?;
    let n = env.get_direct_buffer_capacity(b).ok()?;
    if p.is_null() {
        return None;
    }
    Some(std::slice::from_raw_parts_mut(p, n))
}
unsafe fn floats<'a>(env: &JNIEnv, b: &JByteBuffer) -> Option<&'a mut [f32]> {
    let buf = bytes(env, b)?;
    if buf.as_ptr().align_offset(4) != 0 {
        return None;
    }
    Some(std::slice::from_raw_parts_mut(
        buf.as_mut_ptr().cast(),
        buf.len() / 4,
    ))
}
#[no_mangle]
pub extern "system" fn Java_physicsbruhh_sim_NativeWater_nCreate(_: JNIEnv, _: JClass) -> jlong {
    catch_unwind(|| Box::into_raw(Box::<Water>::default()) as jlong).unwrap_or(0)
}
#[no_mangle]
pub extern "system" fn Java_physicsbruhh_sim_NativeWater_nDestroy(_: JNIEnv, _: JClass, h: jlong) {
    if h != 0 {
        let _ = catch_unwind(|| unsafe { drop(Box::from_raw(h as *mut Water)) });
    }
}
#[no_mangle]
pub extern "system" fn Java_physicsbruhh_sim_NativeWater_nMap(
    env: JNIEnv,
    _: JClass,
    h: jlong,
    x: jint,
    z: jint,
    layout: JByteBuffer,
) -> jint {
    guard(|| unsafe {
        world(h)?
            .waves
            .map([x, z], floats(&env, &layout)?.get(..3072)?);
        Some(0)
    })
}
#[no_mangle]
pub extern "system" fn Java_physicsbruhh_sim_NativeWater_nWaves(
    env: JNIEnv,
    _: JClass,
    h: jlong,
    pushes: JByteBuffer,
    n: jint,
) -> jint {
    guard(|| unsafe {
        let w = &mut world(h)?.waves;
        if n < 0 {
            w.clear();
        } else {
            w.tick(floats(&env, &pushes)?.get(..n as usize * 4)?);
        }
        Some(0)
    })
}
#[no_mangle]
pub extern "system" fn Java_physicsbruhh_sim_NativeWater_nWrite(
    env: JNIEnv,
    _: JClass,
    h: jlong,
    eye: jint,
    out: JByteBuffer,
) -> jint {
    guard(|| unsafe {
        world(h)?
            .waves
            .write(eye, bytes(&env, &out)?.get_mut(..65536)?);
        Some(0)
    })
}
#[no_mangle]
pub extern "system" fn Java_physicsbruhh_sim_NativeWater_nPrepare(
    env: JNIEnv,
    _: JClass,
    h: jlong,
    x: jint,
    y: jint,
    z: jint,
    outlets: JByteBuffer,
    n: jint,
    cells: JByteBuffer,
) -> jint {
    guard(|| unsafe {
        if !(0..=16).contains(&n) {
            return None;
        }
        let s = floats(&env, &outlets)?.get(..n as usize * 6)?;
        if s.iter().any(|a| !a.is_finite() || a.abs() > 23.0) {
            return None;
        }
        let j = world(h)?.jets.get_or_insert_with(jets::Jets::default);
        Some(j.prepare([x, y, z], s, floats(&env, &cells)?) as jint)
    })
}
#[no_mangle]
pub extern "system" fn Java_physicsbruhh_sim_NativeWater_nJets(
    env: JNIEnv,
    _: JClass,
    h: jlong,
    outlets: JByteBuffer,
    n: jint,
    amount: jint,
    cells: JByteBuffer,
    fast: jboolean,
    retain: jboolean,
    output: JByteBuffer,
) -> jint {
    guard(|| unsafe {
        if !(0..=16).contains(&n) || !(1..=6).contains(&amount) {
            return None;
        }
        let j = world(h)?.jets.as_mut()?;
        let s = floats(&env, &outlets)?.get(..n as usize * 6)?;
        j.retain = retain != 0;
        j.tick(s, amount as usize, floats(&env, &cells)?, fast != 0);
        let out = floats(&env, &output)?;
        let mesh = &j.mesh;
        let size = 6 + j.impacts.len() * 5 + mesh.faces.len() * 4 + mesh.points.len() * 8;
        if out.len() < size {
            return None;
        }
        out[0] = j.impacts.len() as f32;
        out[1] = mesh.faces.len() as f32;
        out[2] = mesh.points.len() as f32;
        out[3] = j.grid.active() as f32;
        out[4] = j.grid.divergence;
        out[5] = j.grid.residual;
        let mut i = 6;
        for hit in &j.impacts {
            out[i..i + 5].copy_from_slice(hit);
            i += 5;
        }
        for face in &mesh.faces {
            for &v in face {
                out[i] = v as f32;
                i += 1;
            }
        }
        for p in &mesh.points {
            out[i..i + 7].copy_from_slice(p);
            i += 7;
        }
        out[i..size].copy_from_slice(&mesh.flow);
        Some(j.len() as jint)
    })
}

#[no_mangle]
pub extern "system" fn Java_physicsbruhh_sim_NativeWater_nVolume(
    env: JNIEnv,
    _: JClass,
    h: jlong,
    x: jint,
    y: jint,
    z: jint,
    group: jint,
    params: JByteBuffer,
    remove: jboolean,
) -> jint {
    guard(|| unsafe {
        let j = world(h)?.jets.get_or_insert_with(jets::Jets::default);
        let s = if remove != 0 {
            &[][..]
        } else {
            &floats(&env, &params)?[..12]
        };
        if s.iter().any(|a| !a.is_finite() || a.abs() > 48.0) {
            return None;
        }
        if !s.is_empty() && (s[3..6].iter().any(|d| *d <= 0.0) || group == 0 || group < -2) {
            return None;
        }
        let added = j.volume([x, y, z], group, s);
        Some((j.len() << 16 | added) as jint)
    })
}

#[no_mangle]
pub extern "system" fn Java_physicsbruhh_sim_NativeWater_nSpray(
    env: JNIEnv,
    _: JClass,
    h: jlong,
    out: JByteBuffer,
) -> jint {
    guard(|| unsafe { Some(world(h)?.jets.as_ref()?.spray(floats(&env, &out)?) as jint) })
}

#[no_mangle]
pub extern "system" fn Java_physicsbruhh_sim_NativeWater_nFringe(
    env: JNIEnv,
    _: JClass,
    h: jlong,
    input: JByteBuffer,
) -> jint {
    guard(|| unsafe {
        world(h)?
            .waves
            .fringe(floats(&env, &input)?.get(..64 * 64 * 3)?);
        Some(0)
    })
}

#[no_mangle]
pub extern "system" fn Java_physicsbruhh_sim_NativeWater_nPlants(
    env: JNIEnv,
    _: JClass,
    h: jlong,
    input: JByteBuffer,
    seeds: jint,
    fields: jint,
    output: JByteBuffer,
) -> jint {
    guard(|| unsafe {
        if !(0..=4096).contains(&seeds) || !(0..=24).contains(&fields) {
            return None;
        }
        let w = world(h)?;
        // Direct buffer views may share storage even when the Java objects
        // are distinct. Reject overlap before forming the two Rust slices.
        let a = env.get_direct_buffer_address(&input).ok()? as usize;
        let b = env.get_direct_buffer_address(&output).ok()? as usize;
        if a < b.checked_add(env.get_direct_buffer_capacity(&output).ok()?)?
            && b < a.checked_add(env.get_direct_buffer_capacity(&input).ok()?)?
        {
            return None;
        }
        let data = floats(&env, &input)?.get(..(seeds + fields) as usize * 8)?;
        if data.iter().any(|a| !a.is_finite()) {
            return None;
        }
        let (sprouts, forces) = data.split_at(seeds as usize * 8);
        if sprouts.chunks_exact(8).any(|s| {
            !(-16.0..48.).contains(&s[0])
                || !(-16.0..48.).contains(&s[1])
                || !(0.0..=2.).contains(&s[3])
                || !(0.0..1.).contains(&s[4])
        }) || forces
            .chunks_exact(8)
            .any(|f| f[2] <= 0. || !(0.0..=3.).contains(&f[7]))
        {
            return None;
        }
        Some(
            w.plants
                .step(&w.waves, sprouts, forces, floats(&env, &output)?)? as jint,
        )
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn translating_a_pool_preserves_its_wave_and_foam() {
        let mut waves = waves::Waves::default();
        let mut map = vec![0.0; 3072];
        map[..1024].fill(63.9);
        waves.map([-16, -16], &map);
        waves.tick(&[16.0, 16.0, 1.0, -5.0]);
        let mut rgba = vec![0; 65536];
        waves.write(64, &mut rgba);
        let before = rgba[4 * (64 * 128 + 64)..][..4].to_vec();
        assert!(before[1] < 128 && before[2] > 0);
        waves.map([-12, -20], &map);
        waves.write(64, &mut rgba);
        assert_eq!(&rgba[4 * (80 * 128 + 48)..][..4], before.as_slice());
        waves.map([-12, 24], &map);
        waves.write(64, &mut rgba);
        assert!(rgba.chunks_exact(4).all(|p| p[1] == 128 && p[2] == 0));
    }
    #[test]
    fn colliding_jets_share_momentum_and_drain() {
        let mut jets = jets::Jets::default();
        let mut map = vec![0.0; 65536];
        let sources = [-2.0, 2.0, 0.0, 6.0, 1.0, 0.0, 2.0, 2.0, 0.0, -6.0, 1.0, 0.0];
        let mut hits = 0;
        for tick in 0..180 {
            let input = if tick < 70 { &sources[..] } else { &[] };
            let n = jets.prepare([0; 3], input, &mut map);
            for k in &mut map[..n] {
                *k = if ((*k as i32 >> 6) & 63) < 32 {
                    -2.0
                } else {
                    0.0
                };
            }
            jets.tick(input, 6, &map, false);
            if tick == 60 {
                assert!(jets.mesh.faces.len() > 400);
                assert!(jets.mesh.points.iter().flatten().all(|v| v.is_finite()));
                assert!(jets
                    .mesh
                    .points
                    .iter()
                    .any(|p| p[0].abs() < 0.3 && p[1] > 1.0));
            }
            hits += jets.impacts.len();
        }
        assert!(hits > 200);
        assert_eq!(jets.len(), 0);
        assert!(jets.mesh.faces.is_empty());
    }
}
