//! An outlet only keeps the connected component it has actually explored.
//! Each chunk is sampled once, in batches, independently of server view distance.
//! Heights are relative to the lip. A column occupies [bed, top).
use super::{guard, jint, jlong, JByteBuffer, JClass, JNIEnv};
use std::collections::{BinaryHeap, HashMap, VecDeque};

type Point = (i32, i32);
const SIDES: [Point; 4] = [(0, -1), (-1, 0), (1, 0), (0, 1)];
const HEADER: usize = 12;
const DT: f64 = 0.05;
const CD: f64 = 0.62;
const UNITS: f64 = super::basin::FULL as f64;

#[derive(Clone, Copy)]
struct SideFlow {
    speed: f64,
    rate: f64,
    centre: f64,
}

// Integrate sqrt(2g(h-y)) and its first moment over the wet part
// of a one-metre square port. Factored differences avoid cancellation
// for a deep reservoir. Below the lintel Q falls as h^(3/2).
fn side_flow(h: f64) -> SideFlow {
    if h <= 0. {
        return SideFlow {
            speed: 0.,
            rate: 0.,
            centre: 0.,
        };
    }
    let wet = h.min(1.);
    let a = h.sqrt();
    let b = (h - wet).sqrt();
    let sum = a * a + a * b + b * b;
    let speed = 19.62_f64.sqrt() * (2. / 3.) * sum / (a + b);
    let centre = wet * (2. * a * a * a + 4. * a * a * b + 6. * a * b * b + 3. * b * b * b)
        / (5. * sum * (a + b));
    SideFlow {
        speed,
        rate: CD * wet * speed,
        centre,
    }
}

fn chunk((x, z): Point) -> Point {
    (x >> 4, z >> 4)
}
fn index((x, z): Point) -> usize {
    ((x & 15) | ((z & 15) << 4)) as usize
}

#[derive(Clone, Copy, Default)]
struct Cell {
    bed: u16,
    top: u16,
    epoch: u32,
}

impl Cell {
    fn wet(self) -> bool {
        self.top > self.bed
    }
    fn overlaps(self, next: Self) -> bool {
        self.top.min(next.top) > self.bed.max(next.bed)
    }
}

struct Reservoir {
    root: Point,
    tiles: HashMap<Point, Box<[Cell; 256]>>,
    // A parent is visited before its children. At equal levels remove the
    // latest discovery first, so an outlet or a narrow bridge survives until
    // its tributaries drain. The heap avoids a full-ocean BFS on every tick.
    water: BinaryHeap<(u16, u64, Point)>,
    front: VecDeque<(Point, Point)>,
    epoch: u32,
    rank: u64,
    exposed_sill: u16,
    credit: f64,
}

impl Reservoir {
    fn new(root: Point) -> Self {
        let mut r = Self {
            root,
            tiles: HashMap::new(),
            water: BinaryHeap::new(),
            front: VecDeque::new(),
            epoch: 0,
            rank: 0,
            exposed_sill: 0,
            credit: 0.,
        };
        r.reconnect();
        r
    }

    fn reconnect(&mut self) {
        self.front.clear();
        self.water.clear();
        self.rank = 0;
        self.exposed_sill = 0;
        self.epoch = self.epoch.wrapping_add(1);
        if self.epoch == 0 {
            for tile in self.tiles.values_mut() {
                for c in tile.iter_mut() {
                    c.epoch = 0;
                }
            }
            self.epoch = 1;
        }
        self.front.push_back((self.root, self.root));
    }

    fn get(&self, p: Point) -> Option<Cell> {
        self.tiles.get(&chunk(p)).map(|a| a[index(p)])
    }

    // Only shared wet faces transmit pressure. If a neighbour was touched
    // through a dry ledge it may still be reached from another direction.
    fn explore(&mut self, budget: usize) -> Option<Point> {
        for _ in 0..budget {
            let &(p, from) = self.front.front()?;
            let Some(c) = self.get(p) else {
                return Some(chunk(p));
            };
            self.front.pop_front();
            if c.epoch == self.epoch || !c.wet() {
                continue;
            }
            if p == self.root {
                if c.bed != 0 {
                    continue;
                }
            } else if !self
                .get(from)
                .is_some_and(|parent| parent.epoch == self.epoch && c.overlaps(parent))
            {
                continue;
            }
            self.tiles.get_mut(&chunk(p)).unwrap()[index(p)].epoch = self.epoch;
            self.rank += 1;
            self.water.push((c.top, self.rank, p));
            for (dx, dz) in SIDES {
                let q = (p.0 + dx, p.1 + dz);
                if self
                    .get(q)
                    .is_some_and(|b| b.epoch == self.epoch || !c.overlaps(b))
                {
                    continue;
                }
                if chunk(q) == chunk(p) {
                    self.front.push_front((q, p));
                } else {
                    self.front.push_back((q, p));
                }
            }
        }
        None
    }

    fn supply(&mut self, key: Point, packed: &[i32]) {
        let mut tile = Box::new([Cell::default(); 256]);
        for (c, &word) in tile.iter_mut().zip(packed) {
            c.top = word as u16;
            c.bed = (word >> 16) as u16;
        }
        // External edits (including dams) invalidate connectivity but not
        // the cached heights of other chunks. Rebuild under the same budget.
        if self.tiles.insert(key, tile).is_some() {
            self.reconnect();
        }
    }

    fn donor(&self) -> Option<(Point, u16)> {
        let &(top, _, p) = self.water.peek()?;
        let c = self.get(p)?;
        // Never consume a shallow gateway while its far bank is pending.
        if !self.front.is_empty() && c.bed + 1 >= top {
            return None;
        }
        Some((p, top))
    }

    fn debit(&mut self, p: Point, top: u16) -> Option<()> {
        if self.donor()? != (p, top) || self.credit < 1. {
            return None;
        }
        let (_, rank, _) = self.water.pop()?;
        let c = &mut self.tiles.get_mut(&chunk(p))?[index(p)];
        c.top -= 1;
        if c.wet() {
            self.water.push((c.top, rank, p));
        } else {
            self.exposed_sill = self.exposed_sill.max(c.bed);
        }
        // Once the last overlying layer is gone, some of the remaining
        // water may lie in depressions behind a now dry ridge. Reconnect
        // once per exposed elevation, never once per shore cell.
        if self.exposed_sill > 0 && self.water.peek().is_some_and(|v| v.0 <= self.exposed_sill) {
            self.reconnect();
        }
        self.credit -= 1.;
        Some(())
    }

    // A resolved tank supplies fractions of a block from its local column.
    // Only carry rounding error. A blocked outlet cannot bank pressure.
    fn local(&mut self, out: &mut [i32], units: i32) {
        let flow = side_flow(units as f64 / UNITS);
        let amount = self.credit + DT * flow.rate * UNITS;
        self.credit = amount.fract();
        out[9] = (flow.speed as f32).to_bits() as i32;
        out[10] = (flow.centre as f32).to_bits() as i32;
        out[11] = (amount as i32).min(units);
    }

    fn step(&mut self, out: &mut [i32], advance: bool, side: bool) {
        let need = self.explore(2048);
        out[..HEADER].fill(0);
        if let Some((x, z)) = need {
            out[0] = 1;
            out[1] = x;
            out[2] = z;
        }
        out[3] = if self.front.is_empty() && self.water.is_empty() {
            -1
        } else {
            0
        };
        out[7] = self.get(self.root).map_or(0, |c| c.top as i32);
        out[8] = self.water.len() as i32;
        if let Some(((x, z), top)) = self.donor() {
            // The upstream column sets side pressure even when a taller
            // remote donor replaces its volume. Bottom drains keep their
            // centre-head convention.
            let (speed, rate) = if side {
                let flow = side_flow(out[7] as f64);
                out[10] = (flow.centre as f32).to_bits() as i32;
                (flow.speed, flow.rate)
            } else {
                let speed = (19.62 * (top as f64 - 0.5)).sqrt();
                (speed, CD * speed)
            };
            if advance {
                self.credit = (self.credit + DT * rate).min(2.);
            }
            out[3] = if self.credit >= 1. { 2 } else { 1 };
            out[4] = x;
            out[5] = z;
            out[6] = top as i32;
            out[9] = (speed as f32).to_bits() as i32;
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_physicsbruhh_sim_NativeDrain_nCreate(
    _: JNIEnv,
    _: JClass,
    x: jint,
    z: jint,
) -> jlong {
    Box::into_raw(Box::new(Reservoir::new((x, z)))) as jlong
}

#[no_mangle]
pub extern "system" fn Java_physicsbruhh_sim_NativeDrain_nClose(_: JNIEnv, _: JClass, h: jlong) {
    if h != 0 {
        unsafe { drop(Box::from_raw(h as *mut Reservoir)) }
    }
}

#[no_mangle]
pub extern "system" fn Java_physicsbruhh_sim_NativeDrain_nRun(
    env: JNIEnv,
    _: JClass,
    h: jlong,
    buffer: JByteBuffer,
    op: jint,
    x: jint,
    z: jint,
    value: jint,
) -> jint {
    guard(|| unsafe {
        let r = (h as *mut Reservoir).as_mut()?;
        if op == 3 {
            return Some(r.tiles.contains_key(&(x, z)) as i32);
        }
        let bytes = super::bytes(&env, &buffer)?;
        if bytes.as_ptr().align_offset(4) != 0 || bytes.len() < (HEADER + 256) * 4 {
            return None;
        }
        let a = std::slice::from_raw_parts_mut(bytes.as_mut_ptr().cast::<i32>(), HEADER + 256);
        match op {
            0 => r.step(a, value != 0, x != 0),
            4 if value >= 0 => r.local(a, value),
            1 => r.supply((x, z), &a[HEADER..]),
            2 => r.debit((x, z), value as u16)?,
            _ => return None,
        }
        Some(0)
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    fn finish(r: &mut Reservoir, f: impl Fn(i32, i32) -> i32) {
        while !r.front.is_empty() {
            if let Some((x, z)) = r.explore(512) {
                let a: [i32; 256] =
                    std::array::from_fn(|i| f(x * 16 + i as i32 % 16, z * 16 + i as i32 / 16));
                r.supply((x, z), &a);
            }
        }
    }
    #[test]
    fn beyond_old_radius_and_negative_seams() {
        let mut r = Reservoir::new((-17, -16));
        finish(&mut r, |x, z| {
            if (-2049..=2049).contains(&x) && z == -16 {
                1
            } else {
                0
            }
        });
        assert_eq!(r.water.len(), 4099);
        for _ in 0..4098 {
            let (p, t) = r.donor().unwrap();
            assert_ne!(p, r.root);
            r.credit = 1.;
            r.debit(p, t).unwrap();
        }
        assert_eq!(r.donor(), Some((r.root, 1)));
    }
    #[test]
    fn large_basin_drains_every_layer_to_the_last_cell() {
        let mut r = Reservoir::new((0, 0));
        finish(&mut r, |x, z| {
            if x.abs() <= 512 && z.abs() <= 512 {
                3
            } else {
                0
            }
        });
        assert_eq!(r.water.len(), 1025 * 1025);
        // Advance one cubic metre per iteration. The fractional clock is
        // exercised separately, so this test measures only the graph.
        let mut transferred = 0;
        while let Some((p, top)) = r.donor() {
            if p == r.root {
                assert_eq!(transferred + 1, 1025 * 1025 * (4 - top as usize));
            }
            r.credit = 1.;
            r.debit(p, top).unwrap();
            transferred += 1;
        }
        assert_eq!(transferred, 3 * 1025 * 1025);
        assert!(r.water.is_empty() && r.front.is_empty());
    }
    #[test]
    fn submerged_shelf_and_new_dam() {
        let mut r = Reservoir::new((0, 0));
        finish(&mut r, |x, z| {
            if z == 0 && (0..=140).contains(&x) {
                match x {
                    16 => (2 << 16) | 3,
                    140 => 7,
                    _ => 3,
                }
            } else {
                0
            }
        });
        assert_eq!(r.donor(), Some(((140, 0), 7)));
        r.supply((1, 0), &[0; 256]);
        finish(&mut r, |_, _| 0);
        assert_eq!(r.water.len(), 16);
    }
    #[test]
    fn receding_water_strands_the_pool_behind_a_sill() {
        let mut r = Reservoir::new((1, 1));
        finish(&mut r, |x, z| {
            if z == 1 {
                match x {
                    1 | 3 => 3,
                    2 => (2 << 16) | 3,
                    _ => 0,
                }
            } else {
                0
            }
        });
        for _ in 0..5 {
            let (p, t) = r.donor().unwrap();
            r.credit = 1.;
            r.debit(p, t).unwrap();
            finish(&mut r, |_, _| 0);
        }
        assert!(r.donor().is_none());
        assert_eq!(r.get((3, 1)).unwrap().top, 2);
        assert_eq!(r.get(r.root).unwrap().top, 0);
    }
    #[test]
    fn waiting_for_a_chunk_keeps_the_last_layer() {
        let mut r = Reservoir::new((15, 1));
        r.supply((0, 0), &[1; 256]);
        assert!(r.explore(2048).is_some());
        assert_eq!(r.donor(), None);
        finish(&mut r, |_, _| 0);
        assert_eq!(r.water.len(), 256);
    }
    #[test]
    fn wetted_side_port_drains_continuously() {
        let full = side_flow(1.);
        assert!((full.rate - 1.8308).abs() < 0.001);
        assert!((full.centre - 0.4).abs() < 1e-8);
        let low = side_flow(0.25);
        assert!((low.rate * 8. - full.rate).abs() < 1e-8);
        assert!((low.speed * 2. - full.speed).abs() < 1e-8);
        assert!((low.centre - 0.1).abs() < 1e-8);
        let deep = side_flow(25.);
        assert!((deep.speed - (19.62_f64 * 24.5).sqrt()).abs() < 0.001);
        assert!((0.498..0.5).contains(&deep.centre));
        assert!(side_flow(1.00001).rate - full.rate < 0.0001);
        assert_eq!(side_flow(0.).rate, 0.);
        let mut r = Reservoir::new((0, 0));
        let mut a = [0; HEADER];
        let mut total = 0;
        for _ in 0..200 {
            r.local(&mut a, 32);
            total += a[11];
        }
        assert_eq!(total, (low.rate * 10. * UNITS) as i32);
    }

    #[test]
    fn discharge_conserves_fractional_volume() {
        let mut r = Reservoir::new((0, 0));
        finish(&mut r, |x, z| if x == 0 && z == 0 { 10 } else { 0 });
        let mut a = [0; HEADER];
        for _ in 0..20 {
            r.step(&mut a, true, false);
            if a[3] == 2 {
                r.debit((0, 0), a[6] as u16).unwrap();
            }
        }
        assert!(a[6] < 10 && a[6] > 0);
        assert!(r.credit < 1.);
    }
}
