//! Local damped free surface in blocks and seconds. Reflect at shorelines and
//! transfer disturbances in world coordinates when the camera moves.
const BLOCKS: usize = 32;
const CELL: usize = 4;
const N: usize = BLOCKS * CELL;
const SIZE: usize = N * N;
const AREA: usize = BLOCKS * BLOCKS;
const DT: f32 = 1.0 / 40.0;
const ACCEL: f32 = 4.2 * 4.2 * 16.0 * DT;
const DRY: f32 = f32::NEG_INFINITY;

#[derive(Clone, Copy, Default)]
struct State {
    h: f32,
    old: f32,
    speed: f32,
    foam: f32,
}

pub struct Waves {
    origin: [i32; 2],
    rest: Vec<f32>,
    drift: Vec<[f32; 2]>,
    links: Vec<u8>,
    grid: Vec<State>,
    scratch: Vec<State>,
    currents: bool,
    // Coarse outer ring for vegetation, independent of the wave stencil.
    fringe: Vec<[f32; 3]>,
}

impl Default for Waves {
    fn default() -> Self {
        Self {
            origin: [0; 2],
            rest: vec![DRY; AREA],
            drift: vec![[0.0; 2]; AREA],
            links: vec![0; SIZE],
            grid: vec![State::default(); SIZE],
            scratch: vec![State::default(); SIZE],
            currents: false,
            fringe: Vec::new(),
        }
    }
}

fn column(i: usize) -> usize {
    i / N / CELL * BLOCKS + i % N / CELL
}

impl Waves {
    pub(super) fn origin(&self) -> [i32; 2] {
        self.origin
    }
    pub(super) fn fringe(&mut self, data: &[f32]) {
        self.fringe.resize(64 * 64, [DRY, 0., 0.]);
        for (c, v) in self.fringe.iter_mut().zip(data.chunks_exact(3)) {
            *c = [v[0], v[1], v[2]];
        }
    }

    pub(super) fn surface(&self, x: f32, z: f32) -> Option<(f32, [f32; 2])> {
        if !(0.0..BLOCKS as f32).contains(&x) || !(0.0..BLOCKS as f32).contains(&z) {
            if !(-16.0..48.).contains(&x) || !(-16.0..48.).contains(&z) {
                return None;
            }
            let c = self
                .fringe
                .get((z.floor() as i32 + 16) as usize * 64 + (x.floor() as i32 + 16) as usize)?;
            return c[0].is_finite().then_some((c[0], [c[1], c[2]]));
        }
        let i = z as usize * BLOCKS + x as usize;
        // The foam transport grid measures drift in quarter-cells per tick.
        self.rest[i]
            .is_finite()
            .then(|| (self.rest[i], self.drift[i].map(|d| d * 20. / CELL as f32)))
    }

    pub fn clear(&mut self) {
        self.grid.fill(State::default());
    }

    /// Input is three planes: surface height, X current, Z current.
    pub fn map(&mut self, origin: [i32; 2], data: &[f32]) {
        let dx = origin[0] - self.origin[0];
        let dz = origin[1] - self.origin[1];
        self.currents = false;
        for p in 0..AREA {
            let (x, z) = (p % BLOCKS, p / BLOCKS);
            let (a, b) = (x as i32 + dx, z as i32 + dz);
            let h = data[p];
            let wet = h.is_finite();
            let retain = wet
                && (0..BLOCKS as i32).contains(&a)
                && (0..BLOCKS as i32).contains(&b)
                && (self.rest[b as usize * BLOCKS + a as usize] - h).abs() <= 0.55;
            let west = wet && x > 0 && (data[p - 1] - h).abs() < 0.55;
            let east = wet && x + 1 < BLOCKS && (data[p + 1] - h).abs() < 0.55;
            let north = wet && z > 0 && (data[p - BLOCKS] - h).abs() < 0.55;
            let south = wet && z + 1 < BLOCKS && (data[p + BLOCKS] - h).abs() < 0.55;
            if wet {
                let vx = data[AREA + p] + if west { data[p - 1] - h } else { 0.0 }
                    - if east { data[p + 1] - h } else { 0.0 };
                let vz = data[2 * AREA + p] + if north { data[p - BLOCKS] - h } else { 0.0 }
                    - if south { data[p + BLOCKS] - h } else { 0.0 };
                let scale = ((vx.abs() + vz.abs()) / 0.85).max(1.0);
                self.drift[p] = [vx / scale, vz / scale];
                self.currents |= vx != 0.0 || vz != 0.0;
            }
            for j in 0..CELL {
                for i in 0..CELL {
                    let k = (z * CELL + j) * N + x * CELL + i;
                    self.scratch[k] = if retain {
                        self.grid[(b as usize * CELL + j) * N + a as usize * CELL + i]
                    } else {
                        State::default()
                    };
                    self.links[k] = if wet {
                        (i > 0 || west) as u8
                            | (((i + 1 < CELL || east) as u8) << 1)
                            | (((j > 0 || north) as u8) << 2)
                            | (((j + 1 < CELL || south) as u8) << 3)
                    } else {
                        0
                    };
                }
            }
        }
        self.origin = origin;
        self.rest.copy_from_slice(&data[..AREA]);
        std::mem::swap(&mut self.grid, &mut self.scratch);
    }

    /// Positions are relative to the grid origin so that one float retains sub-block precision.
    fn push(&mut self, x: f32, z: f32, radius: f32, impulse: f32) {
        if !(0.0..BLOCKS as f32).contains(&x) || !(0.0..BLOCKS as f32).contains(&z) {
            return;
        }
        let height = self.rest[z as usize * BLOCKS + x as usize];
        if !height.is_finite() {
            return;
        }
        let (cx, cz) = (x * 4.0 - 0.5, z * 4.0 - 0.5);
        let r = (radius.abs() * 4.0).clamp(1.5, 10.0);
        for j in (cz - r) as usize..=((cz + r) as usize).min(N - 1) {
            for i in (cx - r) as usize..=((cx + r) as usize).min(N - 1) {
                let a = j * N + i;
                let (u, v) = (i as f32 - cx, j as f32 - cz);
                let q = (u * u + v * v) / (r * r);
                if q >= 1.0 || (self.rest[column(a)] - height).abs() >= 0.55 {
                    continue;
                }
                let k = (1.0 - q) * (1.0 - q);
                let p = &mut self.grid[a];
                // A negative radius is a bubble dose, independent of the
                // wave impulse. Repeated impacts fill the remaining area.
                if radius < 0. {
                    p.foam += (1. - p.foam) * (k * impulse).clamp(0., 1.);
                    continue;
                }
                p.speed = (p.speed + impulse * k * (1.0 - 4.0 * q)).clamp(-5.0, 5.0);
                p.foam = p.foam.max((k * (impulse.abs() - 0.35) * 0.55).min(1.0));
            }
        }
    }

    pub fn tick(&mut self, pushes: &[f32]) {
        for p in pushes.chunks_exact(4) {
            self.push(p[0], p[1], p[2], p[3]);
        }
        // Double buffer each symplectic step. Transport foam upwind on both
        // steps and keep the previous height for interpolation in the shader.
        for step in 0..2 {
            for (i, &m) in self.links.iter().enumerate() {
                if m == 0 {
                    continue;
                }
                let s = self.grid[i];
                let w = if m & 1 != 0 { self.grid[i - 1] } else { s };
                let e = if m & 2 != 0 { self.grid[i + 1] } else { s };
                let n = if m & 4 != 0 { self.grid[i - N] } else { s };
                let b = if m & 8 != 0 { self.grid[i + N] } else { s };
                let lap = (w.h - s.h) + (e.h - s.h) + (n.h - s.h) + (b.h - s.h);
                let speed = 0.962 * (s.speed + ACCEL * lap - DT * 4.0 * s.h);
                let breaking = (-lap * 5.0 + speed.abs() * 0.22 - 0.4).max(0.0);
                let mut foam = s.foam;
                if self.currents {
                    let [x, z] = self.drift[column(i)];
                    let fx = if x > 0.0 { w.foam } else { e.foam };
                    let fz = if z > 0.0 { n.foam } else { b.foam };
                    foam += 0.5 * (x.abs() * (fx - foam) + z.abs() * (fz - foam));
                }
                // D=0.22 m²/s on a 0.25 m grid. Reflect at each dry
                // face. A finite lifetime leaves a wake after impact.
                let diffusion = w.foam + e.foam + n.foam + b.foam - 4. * s.foam;
                self.scratch[i] = State {
                    h: (s.h + DT * speed).clamp(-0.22, 0.22),
                    old: if step == 0 { s.h } else { s.old },
                    speed,
                    foam: ((foam + 0.088 * diffusion) * 0.984 + breaking * 0.24).clamp(0., 1.),
                };
            }
            std::mem::swap(&mut self.grid, &mut self.scratch);
        }
    }

    pub fn write(&self, eye: i32, rgba: &mut [u8]) {
        for (i, texel) in rgba[..SIZE * 4].chunks_exact_mut(4).enumerate() {
            let s = self.grid[i];
            let level = self.rest[column(i)];
            texel[0] = (128.5 + 512.0 * s.old) as u8;
            texel[1] = (128.5 + 512.0 * s.h) as u8;
            texel[2] = (255.0 * s.foam + 0.5) as u8;
            texel[3] = (128.5 + (level - eye as f32) * 4.0) as u8;
        }
    }
}

// Reconstruct depth-averaged currents on the visible surface. Route equal
// drawdown from each connected wet column to the aperture. Split the flux
// over all equally short wet paths, so a channel speeds up where it narrows.
// This grid only advects foam and floating objects. It never limits the
// server reservoir or decides which world blocks hold the volume.
fn withdrawal(map: &mut [f32], root: usize, flux_per_depth: f32, surface: f32) {
    let (h, flow) = map.split_at_mut(AREA);
    if !h[root].is_finite() || (h[root] - surface).abs() > 1.5 {
        return;
    }
    let mut order = [0usize; AREA];
    let mut distance = [usize::MAX; AREA];
    let mut flux = [0f32; AREA];
    order[0] = root;
    distance[root] = 0;
    let (mut front, mut len) = (0, 1);
    let links = |p: usize| {
        let (x, z) = (p % BLOCKS, p / BLOCKS);
        [
            p.saturating_sub((x > 0) as usize),
            p + ((x + 1 < BLOCKS) as usize),
            p.saturating_sub(BLOCKS * ((z > 0) as usize)),
            p + BLOCKS * ((z + 1 < BLOCKS) as usize),
        ]
    };
    while front < len {
        let p = order[front];
        front += 1;
        for q in links(p) {
            if distance[q] == usize::MAX && (h[q] - h[p]).abs() < 0.8 {
                order[len] = q;
                len += 1;
                distance[q] = distance[p] + 1;
            }
        }
    }
    let share = flux_per_depth / len as f32;
    for &p in order[1..len].iter().rev() {
        let near = links(p);
        let n = near
            .iter()
            .filter(|&&q| distance[q] < distance[p] && (h[p] - h[q]).abs() < 0.8)
            .count();
        let out = (flux[p] + share) / n as f32;
        for q in near {
            if distance[q] >= distance[p] || (h[p] - h[q]).abs() >= 0.8 {
                continue;
            }
            flux[q] += out;
            let axis = if p.abs_diff(q) == 1 { 0 } else { AREA };
            let speed = out * (CELL as f32 / 20.);
            let v = if q > p { speed } else { -speed };
            flow[axis + p] = (flow[axis + p] + v).clamp(-0.85, 0.85);
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_physicsbruhh_sim_NativeWater_nWithdrawal(
    env: super::JNIEnv,
    _: super::JClass,
    layout: super::JByteBuffer,
    x: i32,
    z: i32,
    surface: f32,
    head: i32,
    speed: f32,
) -> i32 {
    super::guard(|| unsafe {
        if (0..BLOCKS as i32).contains(&x) && (0..BLOCKS as i32).contains(&z) {
            let map = super::floats(&env, &layout)?.get_mut(..3 * AREA)?;
            withdrawal(
                map,
                z as usize * BLOCKS + x as usize,
                0.62 * speed / head.max(1) as f32,
                surface,
            );
        }
        Some(0)
    })
}
