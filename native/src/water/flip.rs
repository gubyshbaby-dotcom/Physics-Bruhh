//! Incompressible free-surface FLIP. World units are metres and seconds. Each
//! cell owns the MAC faces on its three negative sides. Pressure is scaled by
//! dt/(rho*dx), so its discrete gradient is directly a velocity change.
use super::jets::Particle;

const RES: f32 = 3.0;
const SIDE: usize = 160;
const STRIDE: [usize; 3] = [1, SIDE, SIDE * SIDE];
const CORNER: [usize; 8] = [
    0,
    1,
    SIDE,
    SIDE + 1,
    SIDE * SIDE,
    SIDE * SIDE + 1,
    SIDE * SIDE + SIDE,
    SIDE * SIDE + SIDE + 1,
];
const AIR: i32 = 0;
const SOLID: i32 = -1;
const FLIP: f32 = 0.96;

#[derive(Default, Clone, Copy)]
struct Cell {
    key: usize,
    kind: i32, // positive indices are pressure unknowns
    weight: [f32; 3],
    old: [f32; 3],
    u: [f32; 3],
    valid: u8,
    fluid: u8,
    mass: f32,
}
#[derive(Default)]
struct Row {
    cell: usize,
    other: [usize; 6],
    hi: [usize; 3],
    inv: f32,
    rhs: f32,
}

pub(super) struct Grid {
    // One small indirection per potential cell. Only touch the active stencil.
    slots: Vec<u32>,
    cells: Vec<Cell>,
    rows: Vec<Row>,
    pressure: Vec<f32>,
    pub divergence: f32,
    pub residual: f32,
}

impl Default for Grid {
    fn default() -> Self {
        Self {
            slots: vec![0; SIDE * SIDE * SIDE],
            cells: vec![Cell::default()],
            rows: vec![],
            pressure: vec![],
            divergence: 0.0,
            residual: 0.0,
        }
    }
}

#[inline]
fn coords(p: [f32; 3]) -> [f32; 3] {
    p.map(|x| x * RES + (SIDE / 2) as f32)
}
#[inline]
fn key(p: [f32; 3]) -> usize {
    p[0] as usize + SIDE * (p[1] as usize + SIDE * p[2] as usize)
}
fn center(k: usize) -> [f32; 3] {
    [k % SIDE, k / SIDE % SIDE, k / (SIDE * SIDE)]
        .map(|i| (i as f32 + 0.5 - (SIDE / 2) as f32) / RES)
}
#[inline]
fn stencil(mut q: [f32; 3], axis: usize) -> (usize, [f32; 8]) {
    for k in 0..3 {
        if k != axis {
            q[k] -= 0.5;
        }
    }
    let [x, y, z] = q.map(|v| v - v.floor());
    let a = (1.0 - x) * (1.0 - y);
    let b = x * (1.0 - y);
    let c = (1.0 - x) * y;
    let d = x * y;
    (
        key(q),
        [
            a * (1.0 - z),
            b * (1.0 - z),
            c * (1.0 - z),
            d * (1.0 - z),
            a * z,
            b * z,
            c * z,
            d * z,
        ],
    )
}
impl Grid {
    pub fn active(&self) -> usize {
        self.rows.len()
    }
    #[inline]
    fn touch(&mut self, k: usize) -> usize {
        let slot = &mut self.slots[k];
        if *slot == 0 {
            *slot = self.cells.len() as u32;
            self.cells.push(Cell {
                key: k,
                ..Cell::default()
            });
        }
        *slot as usize
    }
    fn rasterize(&mut self, particles: &[Particle], solid: impl Fn([f32; 3]) -> bool) {
        for c in self.cells.drain(1..) {
            self.slots[c.key] = 0;
        }
        self.rows.clear();
        for p in particles {
            let q = coords(p.p);
            let id = self.touch(key(q));
            if self.cells[id].kind == AIR {
                if solid(center(self.cells[id].key)) {
                    self.cells[id].kind = SOLID;
                } else {
                    self.rows.push(Row {
                        cell: id,
                        ..Row::default()
                    });
                    self.cells[id].kind = self.rows.len() as i32;
                }
            }
            for a in 0..4 {
                let (base, w) = stencil(q, a);
                for i in 0..8 {
                    let id = self.touch(base + CORNER[i]);
                    let cell = &mut self.cells[id];
                    if a == 3 {
                        cell.mass += w[i];
                    } else {
                        cell.old[a] += p.v[a] * w[i];
                        cell.weight[a] += w[i];
                    }
                }
            }
        }
        // Every fluid/air face needs a velocity even if a particle landed
        // exactly on the opposite face and deposited zero weight here.
        for r in 0..self.rows.len() {
            let k = self.cells[self.rows[r].cell].key;
            for step in STRIDE {
                self.touch(k - step);
                self.touch(k + step);
            }
        }
        for c in &mut self.cells[1..] {
            if c.kind == AIR && solid(center(c.key)) {
                c.kind = SOLID;
            }
            for a in 0..3 {
                if c.weight[a] > 1e-8 {
                    c.old[a] /= c.weight[a];
                }
                c.u[a] = c.old[a];
            }
        }
    }

    // Fill one sparse halo around the liquid. Before projection only
    // weighted open faces supply missing data. Afterwards use the same
    // neighbours for both velocity fields so their FLIP difference is
    // meaningful. A filled face never becomes a donor within this pass.
    fn extend(&mut self, projected: bool) {
        for i in 1..self.cells.len() {
            let k = self.cells[i].key;
            for a in 0..3 {
                let bit = 1 << a;
                let covered = self.cells[i].fluid & bit != 0;
                if projected {
                    if covered {
                        continue;
                    }
                } else if !covered || self.cells[i].weight[a] > 1e-8 {
                    continue;
                }
                let (mut n, mut old, mut u) = (0, 0., 0.);
                for stride in STRIDE {
                    for pos in [k - stride, k + stride] {
                        let nb = &self.cells[self.slots[pos] as usize];
                        if nb.fluid & bit == 0 || (!projected && nb.weight[a] <= 1e-8) {
                            continue;
                        }
                        n += 1;
                        old += nb.old[a];
                        u += nb.u[a];
                    }
                }
                if n > 0 {
                    self.cells[i].old[a] = old / n as f32;
                    self.cells[i].u[a] = u / n as f32;
                    self.cells[i].valid |= bit;
                }
            }
        }
    }

    fn project(&mut self, dt: f32, rounds: usize) {
        self.pressure.clear();
        self.pressure.resize(self.rows.len() + 1, 0.0); // index zero = atmosphere
        for r in &self.rows {
            let k = self.cells[r.cell].key;
            for a in 0..3 {
                let hi = self.slots[k + STRIDE[a]] as usize;
                let lo = self.slots[k - STRIDE[a]] as usize;
                if self.cells[lo].kind != SOLID {
                    self.cells[r.cell].fluid |= 1 << a;
                }
                if self.cells[hi].kind != SOLID {
                    self.cells[hi].fluid |= 1 << a;
                }
            }
        }
        self.extend(false);
        for c in &mut self.cells[1..] {
            c.valid = c.fluid;
            c.u[1] -= 9.81 * dt;
        }
        let mut initial = 0.0f32;
        for r in &mut self.rows {
            let k = self.cells[r.cell].key;
            let mut diagonal = 0;
            let mut rhs = 0.0;
            for a in 0..3 {
                let hi = self.slots[k + STRIDE[a]] as usize;
                let lo = self.slots[k - STRIDE[a]] as usize;
                r.hi[a] = hi;
                for (j, id, f) in [(0, lo, r.cell), (1, hi, hi)] {
                    let kind = self.cells[id].kind;
                    r.other[2 * a + j] = kind.max(0) as usize;
                    if kind == SOLID {
                        self.cells[f].u[a] = 0.0;
                    } else {
                        diagonal += 1;
                    }
                }
                rhs += self.cells[r.cell].u[a] - self.cells[hi].u[a];
            }
            // Small one-sided volume correction for compressed marker clouds.
            // No negative pressure target to suck separated drops together.
            let excess = (self.cells[r.cell].mass / 8.0 - 1.04).clamp(0.0, 0.5);
            r.rhs = rhs + 0.08 * excess / (dt * RES);
            initial += r.rhs * r.rhs;
            r.inv = if diagonal == 0 {
                0.0
            } else {
                1.0 / diagonal as f32
            };
        }
        let p = &mut self.pressure;
        for _ in 0..rounds {
            let mut residual = 0.0;
            for (j, r) in self.rows.iter().enumerate() {
                let mut sum = r.rhs;
                for n in r.other {
                    sum += p[n];
                }
                let correction = sum * r.inv - p[j + 1];
                p[j + 1] += 1.43 * correction;
                residual += correction * correction;
            }
            if residual < 1e-9 + initial * 1e-7 {
                break;
            }
        }
        // Update each open face exactly once. Neumann on the wall, Dirichlet
        // on the free surface. A shared interior face gets both pressures.
        for (j, r) in self.rows.iter().enumerate() {
            let c = r.cell;
            for a in 0..3 {
                let low = self.slots[self.cells[c].key - STRIDE[a]] as usize;
                if self.cells[low].kind != SOLID {
                    self.cells[c].u[a] += p[r.other[2 * a]] - p[j + 1];
                }
                if self.cells[r.hi[a]].kind == AIR {
                    self.cells[r.hi[a]].u[a] += p[j + 1];
                }
            }
        }
        // Measure the actual projected flux imbalance, relative to the same
        // small compression target used to construct the Poisson equation.
        let mut residual = 0.0;
        for r in &self.rows {
            let c = self.cells[r.cell];
            let mut imbalance = 0.08 * (c.mass / 8.0 - 1.04).clamp(0.0, 0.5) / (dt * RES);
            for a in 0..3 {
                imbalance += c.u[a] - self.cells[r.hi[a]].u[a];
            }
            residual += imbalance * imbalance;
        }
        let count = self.rows.len().max(1) as f32;
        self.divergence = RES * (initial / count).sqrt();
        self.residual = RES * (residual / count).sqrt();
    }

    // Normalised interpolation of the valid MAC faces extrapolates velocity
    // into the first air layer without introducing stationary air into FLIP.
    #[inline]
    fn sample(&self, pos: [f32; 3], fallback: [f32; 3], delta: bool) -> ([f32; 3], [f32; 3]) {
        let q = coords(pos);
        let mut vel = fallback;
        let mut change = [0.0; 3];
        for a in 0..3 {
            let (base, w) = stencil(q, a);
            let (mut total, mut v, mut diff) = (0.0, 0.0, 0.0);
            for i in 0..8 {
                let c = &self.cells[self.slots[base + CORNER[i]] as usize];
                if c.valid & (1 << a) == 0 {
                    continue;
                }
                total += w[i];
                v += c.u[a] * w[i];
                if delta {
                    diff += (c.u[a] - c.old[a]) * w[i];
                }
            }
            if total > 1e-5 {
                vel[a] = v / total;
                change[a] = diff / total;
            }
        }
        (vel, change)
    }

    pub fn step(
        &mut self,
        particles: &mut [Particle],
        solid: impl Fn([f32; 3]) -> bool,
        dt: f32,
        fast: bool,
    ) {
        self.rasterize(particles, &solid);
        self.project(dt, if fast { 12 } else { 28 });
        self.extend(true);
        for p in particles {
            let incoming = p.v;
            let (pic, dv) = self.sample(p.p, p.v, true);
            let mut mismatch = 0.0;
            for a in 0..3 {
                let flip = p.v[a] + dv[a];
                mismatch += (flip - pic[a]).powi(2);
                p.v[a] = (pic[a] + FLIP * (flip - pic[a])).clamp(-17.0, 17.0);
            }
            // Second-order midpoint tracer integration uses the projected
            // velocity field, not the noisy individual marker velocity.
            let mid = [0, 1, 2].map(|a| p.p[a] + 0.5 * dt * pic[a].clamp(-17.0, 17.0));
            p.transport = self.sample(mid, pic, false).0.map(|u| u.clamp(-17.0, 17.0));
            let cell = &self.cells[self.slots[key(coords(p.p))] as usize];
            // Entrained air follows the FLIP markers. Above a threshold,
            // fast exposed flow strips air into the boundary layer. Relative
            // motion at collisions adds a much stronger, local source.
            let exposure = (1. - cell.mass / 8.).clamp(0., 1.);
            let speed2 = pic.iter().map(|u| u * u).sum::<f32>();
            p.surface_motion(cell.mass, pic, speed2);
            p.separate(incoming, 1. / RES, &solid);
            let shear = (speed2.sqrt() - 3.5).max(0.);
            let churn = (mismatch.sqrt() - 0.48).max(0.);
            let rate = exposure * (0.020 * shear * shear + 1.65 * churn);
            let decay = 0.62 + 0.70 * (1. - exposure);
            p.foam = (p.foam + dt * rate) / (1. + dt * (decay + rate));
        }
    }
}
