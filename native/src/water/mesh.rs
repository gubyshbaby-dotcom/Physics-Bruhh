//! Surface nets on a sparse lattice. Cache one vertex per cell, one quad per
//! crossed edge. Only the support of the liquid is visited.
const X: i32 = 65536;
const Y: i32 = 256;
const ISO: f32 = 0.32;
const SLOTS: usize = 1 << 17;

#[derive(Clone, Copy, Default)]
struct Voxel {
    key: i32,
    density: f32,
    air: f32,
    momentum: [f32; 3],
    vertex: Option<u32>,
}

pub struct Mesh {
    field: Vec<Voxel>,
    touched: Vec<usize>,
    wet: Vec<i32>,
    pub points: Vec<[f32; 7]>,
    // 6 bits per velocity component, 6 for entrained air. The GPU gets
    // this in the existing fourth vertex channel, exact in a single float.
    pub flow: Vec<f32>,
    pub faces: Vec<[u32; 4]>,
    scale: f32,
    pub overflow: bool,
}

impl Default for Mesh {
    fn default() -> Self {
        Self {
            field: vec![Voxel::default(); SLOTS],
            touched: Vec::new(),
            wet: Vec::new(),
            points: Vec::new(),
            flow: Vec::new(),
            faces: Vec::new(),
            scale: 6.0,
            overflow: false,
        }
    }
}
impl Mesh {
    pub fn begin(&mut self, scale: f32) {
        for s in self.touched.drain(..) {
            self.field[s] = Voxel::default();
        }
        self.wet.clear();
        self.points.clear();
        self.faces.clear();
        self.flow.clear();
        self.scale = scale;
        self.overflow = false;
    }
    fn index(&self, k: i32) -> usize {
        let mut i = ((k as u32).wrapping_mul(0x9e3779b9) >> 15) as usize;
        while self.field[i].key != 0 && self.field[i].key != k {
            i = (i + 1) & (SLOTS - 1);
        }
        i
    }
    fn cell(&mut self, k: i32) -> usize {
        let i = self.index(k);
        if self.field[i].key == 0 {
            self.touched.push(i);
            self.field[i].key = k;
        }
        i
    }
    pub fn add(&mut self, xyz: [f32; 3], velocity: [f32; 3], air: f32, sheet: bool, film: f32) {
        let [a, b, c] = xyz.map(|v| v * self.scale + 128.0);
        if [a, b, c].iter().any(|v| !(6.0..=249.0).contains(v)) || self.touched.len() > 64000 {
            self.overflow = true;
            return;
        }
        // A shallow puddle spreads laterally at the floor. An anisotropic
        // kernel avoids turning a thin continuous film into rows of beads.
        // Falling films accelerate and the spacing along the flow
        // increases. Stretch support along gravity and shrink both
        // horizontal radii to preserve the kernel volume.
        let stretch = if sheet {
            1.
        } else {
            1. + film * (-velocity[1] * 0.25).clamp(0., 2.)
        };
        let base = if sheet { 0.51 - 0.22 * film } else { 0.355 };
        let r = (self.scale * base / stretch.sqrt()).max(1.35);
        let ry = (self.scale * base * stretch).max(1.35);
        let vertical = if sheet { 2.4 } else { (r / ry).powi(2) };
        let inv = 1.0 / (r * r);
        let range = |v: f32, radius: f32| ((v - radius) as i32 + 1)..=((v + radius) as i32);
        for x in range(a, r) {
            let dx = x as f32 - a;
            for y in range(b, ry) {
                let dy = y as f32 - b;
                let xy = dx * dx + vertical * dy * dy;
                for z in range(c, r) {
                    let dz = z as f32 - c;
                    let w = 1.0 - (xy + dz * dz) * inv;
                    if w <= 0.0 {
                        continue;
                    }
                    let w = w * (w * w);
                    let k = x * X + y * Y + z;
                    let slot = self.cell(k);
                    let s = &mut self.field[slot];
                    if s.density < ISO && s.density + w >= ISO {
                        self.wet.push(k);
                    }
                    s.density += w;
                    s.air += w * air;
                    for a in 0..3 {
                        s.momentum[a] += w * velocity[a];
                    }
                }
            }
        }
    }
    pub fn finish(&mut self) {
        for i in 0..self.wet.len() {
            if self.faces.len() + 6 > 24000
                || self.points.len() + 24 > 26000
                || self.touched.len() > 95000
            {
                self.overflow = true;
                break;
            }
            let k = self.wet[i];
            for (step, u, v) in [(X, Y, 1), (Y, 1, X), (1, X, Y)] {
                if self.field[self.index(k + step)].density < ISO {
                    self.quad(k, u, v);
                }
                if self.field[self.index(k - step)].density < ISO {
                    self.quad(k - step, v, u);
                }
            }
        }
    }
    fn quad(&mut self, k: i32, u: i32, v: i32) {
        let face = [k, k - u, k - u - v, k - v].map(|key| self.point(key));
        self.faces.push(face);
    }
    fn point(&mut self, k: i32) -> u32 {
        let slot = self.cell(k);
        if let Some(i) = self.field[slot].vertex {
            return i;
        }
        let (mut sum, mut air) = (0.0, 0.0);
        let mut momentum = [0.0; 3];
        let mut values = [0.0; 8];
        for (i, d) in values.iter_mut().enumerate() {
            let j = i as i32;
            let v = self.field[self.index(k + ((j & 1) * X) + ((j >> 1 & 1) * Y) + (j >> 2))];
            *d = v.density;
            sum += *d;
            air += v.air;
            for a in 0..3 {
                momentum[a] += v.momentum[a];
            }
        }
        let mut normal = [0.0f32; 3];
        let mut p = [0.0f32; 3];
        let mut count = 0.0;
        for (i, &d) in values.iter().enumerate() {
            for axis in 0..3 {
                let mask = 1 << axis;
                if i & mask != 0 {
                    normal[axis] -= d;
                    continue;
                }
                normal[axis] += d;
                let e = values[i | mask];
                if (d < ISO) == (e < ISO) {
                    continue;
                }
                for (j, a) in p.iter_mut().enumerate() {
                    *a += if j == axis {
                        (ISO - d) / (e - d)
                    } else {
                        ((i >> j) & 1) as f32
                    };
                }
                count += 1.0;
            }
        }
        let len = normal.iter().map(|n| n * n).sum::<f32>().sqrt();
        let [nx, ny, nz] = if len < 1e-6 {
            [0.0, 1.0, 0.0]
        } else {
            normal.map(|n| n / len)
        };
        let base = [k >> 16, k >> 8 & 255, k & 255];
        for i in 0..3 {
            p[i] = ((base[i] - 128) as f32 + p[i] / count) / self.scale;
        }
        let id = self.points.len() as u32;
        self.points.push([p[0], p[1], p[2], air / sum, nx, ny, nz]);
        let mut packed = (63. * air / sum).round().clamp(0., 63.) as u32;
        for (i, u) in momentum.iter().enumerate() {
            let code = (32. + 1.8 * u / sum).round().clamp(0., 63.) as u32;
            packed |= code << (6 * (i + 1));
        }
        self.flow.push(packed as f32);
        self.field[slot].vertex = Some(id);
        id
    }
}
