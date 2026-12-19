//! Water uses the same native library as goo and gas. No callbacks into the
//! game while the solvers run. The Java owner confines a handle to one thread.
mod jets;
mod mesh;
mod waves;
use jni::objects::{JByteBuffer, JClass};
use jni::sys::{jboolean, jint, jlong};
use jni::JNIEnv;
use std::panic::{catch_unwind, AssertUnwindSafe};

#[derive(Default)]
struct Water {
    waves: waves::Waves,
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
    output: JByteBuffer,
) -> jint {
    guard(|| unsafe {
        if !(0..=16).contains(&n) || !(1..=6).contains(&amount) {
            return None;
        }
        let j = world(h)?.jets.as_mut()?;
        let s = floats(&env, &outlets)?.get(..n as usize * 6)?;
        j.tick(s, amount as usize, floats(&env, &cells)?, fast != 0);
        let out = floats(&env, &output)?;
        let mesh = &j.mesh;
        let size = 3 + j.impacts.len() * 5 + mesh.faces.len() * 4 + mesh.points.len() * 7;
        if out.len() < size {
            return None;
        }
        out[0] = j.impacts.len() as f32;
        out[1] = mesh.faces.len() as f32;
        out[2] = mesh.points.len() as f32;
        let mut i = 3;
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
        Some(j.len() as jint)
    })
}
