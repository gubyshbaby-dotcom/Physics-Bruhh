use super::mesh::Mesh;
const LIMIT: usize = 1800;
const DT: f32 = 1.0 / 40.0;

#[derive(Clone, Copy, Default)]
struct Particle {
    p: [f32; 3],
    v: [f32; 3],
    foam: f32,
    age: u16,
    next: usize,
}

/// Two 40 Hz substeps share one sparse terrain snapshot. Java fills just the
/// requested cells, including local-space boxes of non-cubic blocks.
pub struct Jets {
    particles: Vec<Particle>,
    heads: Vec<usize>,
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
            heads: vec![0; 8192],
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
fn hash(x: i32, y: i32, z: i32) -> usize {
    ((x.wrapping_mul(73856093) ^ y.wrapping_mul(19349663) ^ z.wrapping_mul(83492791)) & 8191)
        as usize
}
fn random(seed: &mut u32) -> f32 {
    *seed = seed.wrapping_mul(1664525).wrapping_add(1013904223);
    (*seed >> 8) as f32 / 16777216.0
}
impl Jets {
    pub fn len(&self) -> usize {
        self.particles.len()
    }

    pub fn prepare(&mut self, origin: [i32; 3], sources: &[f32], terrain: &mut [f32]) -> usize {
        for k in self.keys.drain(..) {
            self.cells[k] = usize::MAX;
        }
        let delta = [0, 1, 2].map(|i| (self.origin[i] - origin[i]) as f32);
        self.origin = origin;
        self.particles.retain_mut(|p| {
            for i in 0..3 {
                p.p[i] += delta[i];
            }
            p.p.iter().all(|v| v.abs() < 23.0)
        });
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

    fn interact(&mut self) {
        self.heads.fill(usize::MAX);
        for i in 0..self.len() {
            let (prior, rest) = self.particles.split_at_mut(i);
            let a = &mut rest[0];
            let [x, y, z] = a.p.map(|v| (v * 2.5).floor() as i32);
            for u in x - 1..=x + 1 {
                for v in y - 1..=y + 1 {
                    for w in z - 1..=z + 1 {
                        let mut j = self.heads[hash(u, v, w)];
                        while j != usize::MAX {
                            let b = &mut prior[j];
                            j = b.next;
                            let delta = [0, 1, 2].map(|k| a.p[k] - b.p[k]);
                            let r2 = delta.iter().map(|d| d * d).sum::<f32>();
                            if !(1e-8..0.16).contains(&r2) {
                                continue;
                            }
                            let r = r2.sqrt();
                            let weight = 1.0 - 2.5 * r;
                            // Impact between two converging streams. The normal impulse
                            // converts relative motion into a spreading sheet. Only a
                            // sharp collision entrains enough air to throw off drops.
                            let approach =
                                (0..3).map(|k| delta[k] * (b.v[k] - a.v[k])).sum::<f32>() / r;
                            let shock = (approach - 2.8).max(0.0) * weight;
                            if shock > 0.6 {
                                let froth = (0.32 * shock).min(1.0);
                                a.foam = a.foam.max(froth);
                                b.foam = b.foam.max(froth);
                                if shock > 2.0 && self.impacts.len() < 2 {
                                    self.impacts.push([a.p[0], a.p[1], a.p[2], approach, 0.0]);
                                }
                            }
                            let pressure =
                                (weight * ((0.176 - r) * 1.67).max(-0.009) + 0.31 * shock) / r;
                            for k in 0..3 {
                                let impulse =
                                    delta[k] * pressure + 0.029 * weight * (b.v[k] - a.v[k]);
                                a.v[k] += impulse;
                                b.v[k] -= impulse;
                            }
                        }
                    }
                }
            }
            let h = hash(x, y, z);
            a.next = self.heads[h];
            self.heads[h] = i;
        }
    }

    fn material(&self, xyz: [f32; 3], terrain: &[f32]) -> i32 {
        let i = self.cells[key(xyz.map(|v| v.floor() as i32))];
        if i == usize::MAX {
            return -1;
        }
        let code = terrain[i] as i32;
        if code <= 0 {
            return code;
        }
        let local = xyz.map(|v| v - v.floor());
        let start = code as usize;
        let n = terrain[start] as usize;
        for b in terrain[start + 1..start + 1 + n * 6].chunks_exact(6) {
            if (0..3).all(|a| local[a] >= b[a] && local[a] < b[a + 3]) {
                return -1;
            }
        }
        0
    }

    fn advance(&mut self, mut p: Particle, terrain: &[f32]) -> Option<Particle> {
        p.age += 1;
        if p.age > 108 {
            return None;
        }
        p.foam *= 0.96;
        p.v[1] -= 9.81 * DT;
        p.v = p.v.map(|v| v.clamp(-17.0, 17.0));
        let steps = 1 + (p.v.iter().map(|v| v.abs()).fold(0.0f32, f32::max) * DT / 0.18) as usize;
        for _ in 0..steps {
            let mut hit = 0.0f32;
            for k in [0, 2, 1] {
                let mut q = p.p;
                q[k] += p.v[k] * DT / steps as f32;
                let next = q[k];
                if k == 1 {
                    q[k] -= 0.075;
                }
                if self.material(q, terrain) == -1 {
                    hit = hit.max(p.v[k].abs());
                    p.v[k] *= if k == 1 { -0.065 } else { -0.13 };
                    if k == 1 {
                        p.v[0] *= 0.978;
                        p.v[2] *= 0.978;
                    }
                } else {
                    p.p[k] = next;
                }
            }
            if hit > 1.7 {
                let kick = 0.48 * hit;
                p.v[0] += (random(&mut self.seed) - 0.5) * kick;
                p.v[2] += (random(&mut self.seed) - 0.5) * kick;
                p.foam = (hit * 0.21).min(1.0);
                if self.impacts.len() < 12 {
                    self.impacts.push([p.p[0], p.p[1], p.p[2], hit, 0.0]);
                }
            }
            if p.v[1] <= 0.0 && self.material(p.p, terrain) == -2 {
                if self.impacts.len() < 32 {
                    self.impacts.push([p.p[0], p.p[1], p.p[2], -p.v[1], 1.0]);
                }
                return None;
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
            self.interact();
            for i in (0..self.len()).rev() {
                if let Some(p) = self.advance(self.particles[i], terrain) {
                    self.particles[i] = p;
                } else {
                    self.particles.swap_remove(i);
                }
            }
        }
        self.mesh.begin(fast);
        for p in &self.particles {
            self.mesh
                .add(p.p, (p.foam + (-p.v[1] - 1.0).max(0.0) * 0.067).min(1.0));
        }
        self.mesh.finish();
    }
}
