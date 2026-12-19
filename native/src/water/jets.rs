use super::flip::Grid;
use super::mesh::Mesh;
const LIMIT: usize = 12288;
const STREAM: i32 = 0;
const CREST: i32 = -1;
const SPILL: i32 = -2;
const DT: f32 = 1.0 / 40.0;
const CONTACT: f32 = 0.055;

#[derive(Clone, Copy, Default)]
pub(super) struct Particle {
    pub p: [f32; 3],
    pub v: [f32; 3],
    pub transport: [f32; 3],
    pub foam: f32,
    age: u16,
    sheet: bool,
    detached: bool,
    film: f32,
    immersed: f32,
    group: i32,
}

impl Particle {
    fn spray(&self) -> bool {
        self.group == CREST && self.age >= 5 || self.detached && !self.sheet
    }
    // A free sheet leaving a convex lip can share the MAC stencil
    // with the closed face behind it. Retain outgoing momentum within
    // that stencil. Swept contacts still stop motion into the next solid.
    pub(super) fn separate(
        &mut self,
        incoming: [f32; 3],
        dx: f32,
        solid: impl Fn([f32; 3]) -> bool,
    ) {
        if self.group != SPILL || self.immersed > 0. || self.sheet {
            return;
        }
        for axis in [0, 2] {
            let u = incoming[axis];
            if u.abs() < 0.1 {
                continue;
            }
            let mut behind = self.p;
            behind[axis] -= u.signum() * (dx + CONTACT);
            if solid(behind) {
                self.v[axis] = u;
                self.transport[axis] = u;
            }
        }
    }

    pub(super) fn surface_motion(&mut self, mass: f32, pic: [f32; 3], speed2: f32) {
        if self.group != SPILL && self.group != STREAM {
            return;
        }
        let rim = (1. - mass / 6.).clamp(0., 1.);
        if self.age > 3 && !self.sheet && speed2 > 16. {
            // Hysteresis prevents spray flickering back into the surface.
            // A thin sheet carries fewer markers than a filled cell even
            // before it breaks up. Account for the wet aperture when
            // deciding which markers are truly isolated.
            let threshold = if self.detached { 2.35 } else { 1.38 };
            self.detached = mass < threshold * (1. - self.film).powi(2);
            for a in 0..3 {
                self.transport[a] =
                    (self.transport[a] + 0.62 * rim * (self.v[a] - pic[a])).clamp(-17., 17.);
            }
        } else {
            self.detached = false;
        }
    }
}

/// Two 40 Hz substeps share one sparse terrain snapshot. Java fills just the
/// requested cells, including local-space boxes of non-cubic blocks.
pub struct Jets {
    particles: Vec<Particle>,
    pub grid: Grid,
    pub retain: bool,
    cells: Vec<usize>,
    keys: Vec<usize>,
    origin: [i32; 3],
    seed: u32,
    clock: u32,
    pub mesh: Mesh,
    pub impacts: Vec<[f32; 5]>,
}
impl Default for Jets {
    fn default() -> Self {
        Self {
            particles: Vec::with_capacity(LIMIT),
            grid: Grid::default(),
            retain: false,
            cells: vec![usize::MAX; 64 * 64 * 64],
            keys: Vec::new(),
            origin: [0; 3],
            seed: 1987,
            clock: 0,
            mesh: Mesh::default(),
            impacts: Vec::new(),
        }
    }
}
fn key([x, y, z]: [i32; 3]) -> usize {
    ((x + 32) + ((y + 32) << 6) + ((z + 32) << 12)) as usize
}
fn random(seed: &mut u32) -> f32 {
    *seed = seed.wrapping_mul(1664525).wrapping_add(1013904223);
    (*seed >> 8) as f32 / 16777216.0
}
impl Jets {
    pub fn len(&self) -> usize {
        self.particles.len()
    }

    // After breakup the same FLIP markers are drawn as fine spray. Keep
    // integrating them for impacts, without joining isolated drops into blobs.
    pub fn spray(&self, out: &mut [f32]) -> usize {
        let mut count = 0;
        for p in &self.particles {
            if !p.spray() {
                continue;
            }
            if count * 6 + 6 > out.len() {
                break;
            }
            out[count * 6..count * 6 + 3].copy_from_slice(&p.p);
            out[count * 6 + 3..count * 6 + 6].copy_from_slice(&p.v);
            count += 1;
        }
        count
    }

    fn rebase(&mut self, origin: [i32; 3]) {
        let delta = [0, 1, 2].map(|i| (self.origin[i] as i64 - origin[i] as i64) as f32);
        self.origin = origin;
        self.particles.retain_mut(|p| {
            for i in 0..3 {
                p.p[i] += delta[i];
            }
            p.p.iter().all(|v| v.abs() < 23.0)
        });
    }

    // Horizontal ports have a floor and a free surface. Sample equal
    // discharges, not equal heights: the lower layers leave faster. The
    // supplied mean speed includes the client velocity limit.
    fn side_spill(&mut self, a: &[f32], v: [f32; 3], speed: f32) -> usize {
        let h = a[4];
        let wet = h.min(1.);
        let flux = 0.62 * wet * speed * 0.05 * 216.;
        let n = ((flux + random(&mut self.seed)) as usize).min(LIMIT - self.len());
        let bottom = h * h.sqrt();
        let top = (h - wet) * (h - wet).sqrt();
        let mean = (2. / 3.) * (bottom - top) / wet;
        let phase = self.clock as f32 * DT;
        let before = self.len();
        for i in 0..n {
            let time = 0.05 * (i as f32 + random(&mut self.seed)) / n as f32;
            let u = (i as f32 * 0.618034 + random(&mut self.seed) * 0.23 + phase * 3.1).fract();
            let root = (bottom - u * (bottom - top)).cbrt();
            let height = (h - root * root).clamp(0., wet);
            let across =
                (i as f32 * 0.414214 + random(&mut self.seed) * 0.25 + phase * 2.7).fract() - 0.5;
            let shear = (19.1 * (phase - time) + 7.3 * across).sin();
            let factor = root / mean * (1. + 0.035 * shear);
            let mut p = Particle {
                // Below half a metre the sheet contracts to less than
                // one FLIP cell at the vena contracta.
                film: (1. - 2. * wet).max(0.),
                group: SPILL,
                ..Particle::default()
            };
            // Lateral contraction of the sheet leaves room for the wall
            // boundary. Gravity and terrain take over immediately.
            let transverse = if v[0] == 0. { 0 } else { 2 };
            for k in [0, 2] {
                p.v[k] = v[k] * factor;
                p.p[k] = a[k] + time * p.v[k];
            }
            p.p[transverse] += 0.86 * across;
            p.v[transverse] =
                speed * (0.039 * shear + 0.075 * (random(&mut self.seed) - 0.5) - 0.08 * across);
            p.p[1] = a[1] + (0.82 * height - 4.905 * time * time).max(CONTACT);
            p.v[1] = -9.81 * time + 0.022 * speed * shear;
            if p.p.iter().all(|v| v.abs() < 23.) {
                self.particles.push(p);
            }
        }
        self.len() - before
    }

    // The aperture emits a volume Q dt at 216 markers per cubic metre.
    fn spill(&mut self, a: &[f32]) -> usize {
        let v = [a[7], a[8], a[9]];
        let speed = (v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).sqrt();
        if v[1] == 0. && speed > 0. {
            return self.side_spill(a, v, speed);
        }
        let n = (0.62 * speed * 0.05 * 216.).round() as usize;
        let before = self.len();
        let n = n.min(LIMIT - before);
        // Pair the contraction at the lip with coherent shear in the outer
        // layer. Fluctuations are sampled at release time, not per mesh cell.
        let phase = self.clock as f32 * DT;
        for i in 0..n {
            let time = 0.05 * (i as f32 + random(&mut self.seed)) / n as f32;
            let t = phase - time;
            let angle = 2.399963 * i as f32 + phase * 7.7;
            let r = 0.443 * random(&mut self.seed).sqrt();
            let (sin, cos) = angle.sin_cos();
            let rim = (r / 0.443).powi(4);
            let eddy = (17.3 * t + 2. * angle).sin() + 0.48 * (29.7 * t - 3. * angle).sin();
            let profile = 1. + 0.045 * (1. - 2. * (r / 0.443).powi(2)) + 0.057 * rim * eddy;
            let mut p = Particle {
                group: SPILL,
                ..Particle::default()
            };
            let mut j = 0;
            for k in 0..3 {
                p.p[k] = a[k] + time * v[k] * profile;
                p.v[k] = v[k] * profile;
                if v[k] == 0. {
                    let radial = if j == 0 { sin } else { cos };
                    p.p[k] += radial * r;
                    let gust = (13.7 * t + 2.2 * j as f32).sin()
                        + 0.55 * (22.3 * t - 1.6 * j as f32).sin();
                    p.v[k] = -0.42 * r * radial
                        + speed.min(12.)
                            * (0.023 * gust
                                + 0.097 * rim * eddy * radial
                                + (0.035 + 0.21 * rim) * (random(&mut self.seed) - 0.5));
                    j += 1;
                }
            }
            p.p[1] -= 4.905 * time * time;
            p.v[1] -= 9.81 * time;
            if p.p.iter().all(|v| v.abs() < 23.) {
                self.particles.push(p);
            }
        }
        self.len() - before
    }

    /// Stratified equal-mass markers, 2^3 per cell. A positive tag denotes
    /// a conserved volume. Negative tags are the overturning lip of a surge.
    pub fn volume(&mut self, origin: [i32; 3], group: i32, params: &[f32]) -> usize {
        self.rebase(origin);
        if params.is_empty() {
            self.particles.retain(|p| group != 0 && p.group != group);
            return 0;
        }
        if group == SPILL {
            return self.spill(params);
        }
        let [nx, ny, nz] = [3, 4, 5].map(|k| (params[k] * 6.0).round().clamp(1.0, 192.0) as usize);
        let count = nx * ny * nz;
        if count + self.len() > LIMIT {
            return 0;
        }
        let (sin, cos) = params[6].sin_cos();
        let stride = |i: usize, n: usize| (i as f32 + 0.5 - 0.5 * n as f32) / 6.0;
        let mut added = 0;
        for i in 0..nx {
            for j in 0..ny {
                for k in 0..nz {
                    let u = stride(i, nx);
                    let w = stride(k, nz);
                    let x = u * cos - w * sin;
                    let z = u * sin + w * cos;
                    let y = (j as f32 + 0.5) / 6.0;
                    let mut pos = [params[0] + x, params[1] + y, params[2] + z];
                    for a in &mut pos {
                        *a += 0.045 * (random(&mut self.seed) - 0.5);
                    }
                    if pos.iter().any(|a| a.abs() > 22.0) {
                        continue;
                    }
                    let mut v = [
                        params[7] - z * params[10],
                        params[8],
                        params[9] + x * params[10],
                    ];
                    if group == CREST {
                        let falloff = 1.0 - (u * 2.0 / params[3]).abs().powi(4);
                        pos[1] -= params[11] * (1.0 - falloff);
                        pos[1] += 0.19 * (1.9 * u).sin() + 0.12 * (4.1 * u).cos();
                        let forward = 0.26 * (1.42 * u).sin() + 0.38 * y * y;
                        pos[0] -= forward * sin;
                        pos[2] += forward * cos;
                        v[1] += (random(&mut self.seed) - 0.5) * 3.2 + 0.95 * (u * 1.35).sin();
                        let curl = 0.76 + 0.43 * y / params[4];
                        v[0] *= curl;
                        v[2] *= curl;
                        self.particles.push(Particle {
                            p: pos,
                            v,
                            foam: 0.72,
                            group,
                            ..Particle::default()
                        });
                    } else {
                        self.particles.push(Particle {
                            p: pos,
                            v,
                            group,
                            ..Particle::default()
                        });
                    }
                    added += 1;
                }
            }
        }
        added
    }

    pub fn prepare(&mut self, origin: [i32; 3], sources: &[f32], terrain: &mut [f32]) -> usize {
        for k in self.keys.drain(..) {
            self.cells[k] = usize::MAX;
        }
        self.rebase(origin);
        let mut mark = |xyz: [f32; 3], r: i32| {
            let [x, y, z] = xyz.map(|v| v.floor() as i32);
            for k in z - r..=z + r {
                for j in y - r..=y + r {
                    for i in x - r..=x + r {
                        let id = key([i, j, k]);
                        if self.cells[id] == usize::MAX {
                            self.cells[id] = self.keys.len();
                            terrain[self.keys.len()] = id as f32;
                            self.keys.push(id);
                        }
                    }
                }
            }
        };
        for s in sources.chunks_exact(6) {
            mark([s[0], s[1], s[2]], 2);
        }
        for p in &self.particles {
            mark(p.p, 1);
        }
        self.keys.len()
    }
    fn emit(&mut self, s: &[f32], amount: usize) {
        let [vx, vy, vz] = [s[3], s[4], s[5]];
        let h = (vx * vx + vz * vz).sqrt();
        let speed = (h * h + vy * vy).sqrt().max(0.001);
        let (ux, uz) = if h > 0.001 {
            (vz / h, -vx / h)
        } else {
            (1.0, 0.0)
        };
        let tilt = vy / speed;
        let clock = self.clock as f32 * DT;
        let x = (self.origin[0] % 1024) as f32 + s[0];
        let z = (self.origin[2] % 1024) as f32 + s[2];
        let pulse = 1.0 + 0.041 * (17.0 * clock + x).sin() + 0.027 * (31.0 * clock + z).sin();
        let drift = 0.17 * (11.0 * clock + x + z).sin();
        let mut angle = random(&mut self.seed) * std::f32::consts::TAU;
        for i in 0..amount {
            if self.len() >= LIMIT {
                break;
            }
            let r = if i == 0 {
                0.0
            } else {
                0.14 + random(&mut self.seed) * 0.15
            };
            let a = r * angle.cos() * 1.18;
            let b = r * angle.sin() * 0.78;
            angle += 2.4;
            let back = DT * i as f32 / amount as f32;
            self.particles.push(Particle {
                p: [
                    s[0] + a * ux + b * tilt * uz - back * vx,
                    s[1] + b * h / speed - back * vy,
                    s[2] + a * uz - b * tilt * ux - back * vz,
                ],
                v: [
                    vx * pulse + drift * ux + random(&mut self.seed) * 0.58 - 0.29,
                    vy * pulse + random(&mut self.seed) * 0.67 - 0.335,
                    vz * pulse + drift * uz + random(&mut self.seed) * 0.58 - 0.29,
                ],
                ..Particle::default()
            });
        }
    }

    fn material(cells: &[usize], xyz: [f32; 3], terrain: &[f32]) -> i32 {
        let i = cells[key(xyz.map(|v| v.floor() as i32))];
        if i == usize::MAX {
            return -1;
        }
        let code = terrain[i] as i32;
        if code <= 0 {
            return Self::liquid(code, xyz[1]);
        }
        let local = xyz.map(|v| v - v.floor());
        let mut start = code as usize;
        let mut background = 0;
        // A negative list header precedes the usual terrain boxes only in
        // voxels touched by an animated bone. Transform to its unit cube.
        if terrain[start] < 0. {
            let count = (-terrain[start]) as usize;
            background = terrain[start + 1] as i32;
            start += 2;
            for b in terrain[start..start + 12 * count].chunks_exact(12) {
                let d = [0, 1, 2].map(|i| local[i] - b[i]);
                if b[3..]
                    .chunks_exact(3)
                    .all(|a| (d[0] * a[0] + d[1] * a[1] + d[2] * a[2]).abs() <= 1.)
                {
                    return -1;
                }
            }
            start += 12 * count;
        }
        let n = terrain[start] as usize;
        for b in terrain[start + 1..start + 1 + n * 6].chunks_exact(6) {
            if (0..3).all(|a| local[a] >= b[a] && local[a] < b[a + 3]) {
                return -1;
            }
        }
        Self::liquid(background, xyz[1])
    }

    fn liquid(code: i32, y: f32) -> i32 {
        if code >= -2 {
            return code;
        }
        if (y - y.floor()) * 128. < (-2 - code) as f32 {
            -2
        } else {
            0
        }
    }

    // An animated limb can sweep over a marker between snapshots. Project
    // it onto the nearest free face before pressure projection. No allocation
    // or 3-D search for particles that were already clear of the body.
    fn displace(cells: &[usize], p: &mut Particle, terrain: &[f32]) -> bool {
        let i = cells[key(p.p.map(|v| v.floor() as i32))];
        if i == usize::MAX || terrain[i] <= 0. {
            return false;
        }
        let start = terrain[i] as usize;
        if terrain[start] >= 0. {
            return false;
        }
        let mut best = f32::INFINITY;
        let mut destination = p.p;
        let local = p.p.map(|v| v - v.floor());
        for b in terrain[start + 2..start + 2 + 12 * (-terrain[start]) as usize].chunks_exact(12) {
            let d = [0, 1, 2].map(|i| local[i] - b[i]);
            let dot = |a: &[f32]| d[0] * a[0] + d[1] * a[1] + d[2] * a[2];
            if b[3..].chunks_exact(3).any(|axis| dot(axis).abs() > 1.) {
                continue;
            }
            for axis in b[3..].chunks_exact(3) {
                let inv_len = (axis[0] * axis[0] + axis[1] * axis[1] + axis[2] * axis[2]).sqrt();
                for face in [-1., 1.] {
                    let dist = (face - dot(axis)) / inv_len + 0.057 * face;
                    if dist.abs() >= best {
                        continue;
                    }
                    let q = [0, 1, 2].map(|j| p.p[j] + axis[j] * dist / inv_len);
                    if Self::material(cells, q, terrain) != -1 {
                        best = dist.abs();
                        destination = q;
                    }
                }
            }
        }
        if !best.is_finite() {
            return false;
        }
        for j in 0..3 {
            p.v[j] += (destination[j] - p.p[j]) * 8.;
        }
        p.p = destination;
        true
    }

    fn advance(&mut self, mut p: Particle, terrain: &[f32], dt: f32) -> Option<Particle> {
        let max = p.transport.iter().map(|u| u.abs()).fold(0.0f32, f32::max);
        let steps = 1 + (max * dt / CONTACT) as usize;
        let mut hit = 0.0f32;
        for _ in 0..steps {
            for k in [0, 2, 1] {
                let mut q = p.p;
                q[k] += p.transport[k] * dt / steps as f32;
                let mut edge = q;
                edge[k] += CONTACT * p.transport[k].signum();
                if Self::material(&self.cells, edge, terrain) == -1
                    || Self::material(&self.cells, q, terrain) == -1
                {
                    hit = hit.max(p.v[k].abs());
                    p.v[k] = 0.0;
                    p.transport[k] = 0.0;
                } else {
                    p.p[k] = q[k];
                }
            }
            if p.transport[1] <= 0.0 && Self::material(&self.cells, p.p, terrain) == -2 {
                if p.immersed == 0. && self.impacts.len() < 32 {
                    self.impacts
                        .push([p.p[0], p.p[1], p.p[2], -p.transport[1], 1.0]);
                }
                if p.group != SPILL && p.group != STREAM || p.transport[1] > -2.0 {
                    return None;
                }
                p.foam = 1.;
                p.immersed -= p.transport[1] * dt / steps as f32;
                if p.immersed > 0.34 {
                    return None;
                }
            }
        }
        let mut below = p.p;
        below[1] -= 0.135;
        p.sheet = Self::material(&self.cells, below, terrain) == -1;
        if p.sheet {
            // Dissipate tangential motion in contact with rough ground.
            // The one-block sill is still being fed from upstream. Apply
            // bed friction after impact, without arresting a shallow sheet
            // inside the wall before it can reach the outer edge.
            let friction = if p.group == SPILL && p.foam < 0.2 {
                0.24
            } else {
                2.4
            };
            let drag = 1.0 / (1.0 + friction * dt);
            p.v[0] *= drag;
            p.v[2] *= drag;
        }
        if hit > 1.5 || p.foam > 0.82 && p.age % 6 == 0 {
            p.foam = p.foam.max((hit * 0.17).min(1.0));
            if self.impacts.len() < 12 {
                self.impacts
                    .push([p.p[0], p.p[1], p.p[2], hit.max(4.0 * p.foam), 0.0]);
            }
        }
        Some(p)
    }

    pub fn tick(&mut self, sources: &[f32], amount: usize, terrain: &[f32], fast: bool) {
        self.impacts.clear();
        for _ in 0..2 {
            for s in sources.chunks_exact(6) {
                self.emit(s, amount);
            }
            self.clock = self.clock.wrapping_add(1);
            let cells = &self.cells;
            let keep = self.retain;
            self.particles.retain_mut(|p| {
                p.age = p.age.saturating_add(1);
                (p.group != STREAM || keep || p.age <= 108)
                    && (p.group != CREST || p.age <= 66)
                    && (p.group != SPILL || p.age <= 96)
                    && (Self::material(cells, p.p, terrain) != -1
                        || Self::displace(cells, p, terrain))
            });
            let speed = self
                .particles
                .iter()
                .flat_map(|p| p.v)
                .map(f32::abs)
                .fold(0.0, f32::max);
            let substeps = (speed * DT * 3.0 / 0.92).ceil().clamp(1.0, 2.0) as usize;
            let dt = DT / substeps as f32;
            for _ in 0..substeps {
                let cells = &self.cells;
                self.grid.step(
                    &mut self.particles,
                    |p| Self::material(cells, p, terrain) == -1,
                    dt,
                    fast,
                );
                for i in (0..self.len()).rev() {
                    if let Some(p) = self.advance(self.particles[i], terrain, dt) {
                        self.particles[i] = p;
                    } else {
                        self.particles.swap_remove(i);
                    }
                }
            }
        }
        // Reduce only surface sampling if a very dispersed pour would
        // exceed the upload budget. Do not truncate a mesh mid-surface.
        let mut scale = if fast
            || self.len() > 7500
            || self
                .particles
                .iter()
                .any(|p| p.p.iter().any(|x| x.abs() > 19.9))
        {
            4.0
        } else {
            6.0
        };
        loop {
            self.mesh.begin(scale);
            for p in &self.particles {
                if p.spray() {
                    continue;
                }
                self.mesh.add(p.p, p.transport, p.foam, p.sheet, p.film);
                if self.mesh.overflow {
                    break;
                }
            }
            if !self.mesh.overflow {
                self.mesh.finish();
            }
            if !self.mesh.overflow {
                break;
            }
            if scale <= 1.5 {
                self.mesh.begin(scale);
                break;
            }
            scale = match scale as i32 {
                6 => 4.0,
                4 => 3.0,
                3 => 2.0,
                _ => 1.5,
            };
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn rotated_limb_preserves_water_and_space_at_corners() {
        let p = [0.5, 0.5, 0.5];
        let mut cells = vec![usize::MAX; 64 * 64 * 64];
        cells[key([0; 3])] = 0;
        let data = [
            1., -1., -2., 0.5, 0.5, 0.5, 6., 6., 0., -2., 2., 0., 0., 0., 8., 0.,
        ];
        assert_eq!(Jets::material(&cells, p, &data), -1);
        assert_eq!(Jets::material(&cells, [0.7, 0.3, 0.5], &data), -1);
        assert_eq!(Jets::material(&cells, [0.7, 0.7, 0.5], &data), -2);
        let mut marker = Particle {
            p,
            ..Particle::default()
        };
        assert!(Jets::displace(&cells, &mut marker, &data));
        assert_eq!(Jets::material(&cells, marker.p, &data), -2);
        assert!(marker.v.iter().any(|v| v.abs() > 0.));
        assert!(!Jets::displace(&cells, &mut marker, &data));
    }
    fn frame(j: &mut Jets, terrain: &mut [f32], block: impl Fn(i32, i32, i32) -> bool) {
        let n = j.prepare([0; 3], &[], terrain);
        for v in &mut terrain[..n] {
            let k = *v as i32;
            *v = if block((k & 63) - 32, ((k >> 6) & 63) - 32, (k >> 12) - 32) {
                -1.0
            } else {
                0.0
            };
        }
        j.tick(&[], 6, terrain, false);
    }

    #[test]
    fn side_spill_is_fed_only_below_the_waterline() {
        let mut j = Jets::default();
        for (axis, sign) in [(0, 1.), (2, -1.)] {
            let mut sum = [0; 2];
            for (slot, head) in [1.0f32, 0.25].into_iter().enumerate() {
                let mut a = [0.; 12];
                a[3..6].copy_from_slice(&[1., head, 1.]);
                a[7 + axis] = sign * 2.953 * head.sqrt();
                for _ in 0..100 {
                    sum[slot] += j.spill(&a);
                    for p in &j.particles {
                        assert!(p.p[1] >= 0. && p.p[1] < head);
                        assert!(p.v[axis] * sign > 0.);
                        assert!(p.p[2 - axis].abs() <= 0.5);
                    }
                    j.particles.clear();
                }
            }
            assert!((7.5..8.5).contains(&(sum[0] as f32 / sum[1] as f32)));
        }
    }

    #[test]
    fn side_spill_clears_the_sill() {
        for h in [0.25f32, 0.6, 1., 5.] {
            let wet = h.min(1.);
            let speed = 2.953 * (h.powf(1.5) - (h - wet).powf(1.5)) / wet;
            let mut j = Jets::default();
            let mut buf = vec![0.; 64 * 64 * 64];
            let mut impacts = Vec::new();
            for t in 0..76 {
                if t < 48 {
                    j.volume(
                        [0; 3],
                        SPILL,
                        &[0.08, 5., 0.5, 1., h, 1., 0., speed, 0., 0., 0., 0.],
                    );
                }
                let n = j.prepare([0; 3], &[], &mut buf);
                for v in &mut buf[..n] {
                    let k = *v as i32;
                    let (x, y, z) = ((k & 63) - 32, ((k >> 6) & 63) - 32, (k >> 12) - 32);
                    *v = if x == 0 && (y != 5 || z != 0) {
                        -1.
                    } else if y < 0 {
                        -2.
                    } else {
                        0.
                    };
                }
                j.tick(&[], 6, &buf, false);
                impacts.extend(j.impacts.iter().filter(|hit| hit[4] > 0.).map(|hit| hit[0]));
            }
            let mean = impacts.iter().sum::<f32>() / impacts.len() as f32;
            // The one-metre sill supports the stream until the drop.
            // Compare against ballistic travel, allowing half a block
            // for shear, bed friction and the subcell contact margin.
            let expected = 1. + speed * (10.0_f32 / 9.81).sqrt();
            assert!(
                impacts.len() > 50 && (mean - expected).abs() < 0.55,
                "depth {h}, mean {mean}, expected {expected}"
            );
        }
    }

    #[test]
    fn horizontal_spill_hits_fractional_level_and_sheds_spray() {
        let mut j = Jets::default();
        let mut buf = vec![0.; 64 * 64 * 64];
        let mut drops = vec![0.; 6 * 1024];
        let mut hits = 0;
        let mut separated = 0;
        for t in 0..85 {
            if t < 34 {
                j.volume(
                    [0; 3],
                    SPILL,
                    &[0., 5., 0., 1., 1., 1., 0., 9., 0., 0., 0., 0.],
                );
            }
            let n = j.prepare([0; 3], &[], &mut buf);
            for v in &mut buf[..n] {
                *v = match (((*v as i32) >> 6) & 63) - 32 {
                    ..=-1 => -2.,
                    0 => -66.,
                    _ => 0.,
                };
            }
            j.tick(&[], 6, &buf, false);
            if t == 28 {
                assert!(!j.mesh.faces.is_empty());
                assert!(j.particles.iter().any(|p| p.foam > 0.15 && p.p[0] > 5.));
                assert!(j.spray(&mut drops) < j.len() / 2);
            }
            separated = separated.max(j.spray(&mut drops));
            for hit in &j.impacts {
                if hit[4] > 0. {
                    hits += 1;
                    assert!((0.42..=0.50).contains(&hit[1]), "contact at {}", hit[1]);
                }
            }
        }
        assert!(separated > 0 && hits > 10);
        assert_eq!(j.len(), 0);
    }

    #[test]
    fn falling_volume_conserves_markers_and_projects_pressure() {
        let mut j = Jets::default();
        let mut buf = vec![0.0; 64 * 64 * 64];
        let count = j.volume([0; 3], 1, &[0., 2., 0., 2., 2., 2., 0., 2., 0., 0., 0., 0.]);
        assert_eq!(count, 1728);
        let mut max_div = 0.0f32;
        let mut projected = 0;
        for _ in 0..110 {
            frame(&mut j, &mut buf, |x, y, z| {
                y < 0 || y >= 6 || !(-2..2).contains(&x) || !(-2..2).contains(&z)
            });
            assert_eq!(j.len(), count);
            assert!(j.particles.iter().all(|p| p.p[0].abs() < 2.
                && p.p[2].abs() < 2.
                && (0.0..6.0).contains(&p.p[1])
                && p.v.iter().all(|x| x.is_finite())));
            assert!(!j.mesh.overflow && !j.mesh.faces.is_empty());
            max_div = max_div.max(j.grid.divergence);
            if j.grid.divergence > 0.1 && j.grid.residual < 0.15 * j.grid.divergence {
                projected += 1;
            }
        }
        assert!(
            max_div > 1.0 && projected >= 8,
            "max divergence {max_div}, projected frames {projected}"
        );
        assert!(j.particles.iter().map(|p| p.p[1]).sum::<f32>() / (count as f32) < 0.7);
    }

    #[test]
    fn two_layers_pass_above_and_below_one_shelf() {
        let mut j = Jets::default();
        let mut buf = vec![0.0; 64 * 64 * 64];
        for id in 1..=2 {
            j.volume(
                [0; 3],
                id,
                &[
                    -1.,
                    (id - 1) as f32 * 3.0 + 0.2,
                    0.,
                    1.,
                    1.,
                    1.,
                    0.,
                    6.,
                    0.,
                    0.,
                    0.,
                    0.,
                ],
            );
        }
        for _ in 0..9 {
            frame(&mut j, &mut buf, |_, y, _| y < 0 || y == 2);
            assert_eq!(j.len(), 432);
            assert!(j.particles.iter().all(|p| if p.group == 1 {
                p.p[1] < 2.
            } else {
                p.p[1] >= 3.
            }));
        }
        assert!(j.particles.iter().filter(|p| p.p[0] > 0.).count() > 350);
        j.volume([0; 3], 1, &[]);
        assert_eq!(j.len(), 216);
        let before = j.particles[0].p;
        j.rebase([10, 1, 1]);
        assert!((j.particles[0].p[0] - before[0] + 10.0).abs() < 1e-5);
        j.volume([0; 3], 0, &[]);
        assert_eq!(j.len(), 0);
    }
}
