//! Buoyant vegetation in a camera-relative patch. A root keeps its world key
//! after detachment so a section rebuild cannot produce a second plant.
use super::waves::Waves;
use std::collections::HashMap;
use std::f32::consts::TAU;

const DT: f32 = 0.05;
const REED: u8 = 1;
const DUCKWEED: u8 = 2;
const LIMIT: usize = 5376; // <= 65536 texels even with three layers each

#[derive(Default)]
pub(super) struct Plants {
    origin: [i32; 2],
    bodies: HashMap<[i32; 3], Plant>,
    tick: u32,
    torn: u32,
    swallowed: u32,
}

struct Plant {
    p: [f32; 3],
    old: [f32; 3],
    anchor: [f32; 3],
    v: [f32; 2],
    bend: [f32; 2],
    angle: f32,
    spin: f32,
    load: f32,
    depth: f32,
    fallen: f32,
    seen: u32,
    kind: u8,
    seed: f32,
    light: f32,
    habitat: f32,
    flower: bool,
    rooted: bool,
    gone: bool,
}

#[derive(Default)]
struct Flow {
    u: [f32; 2],
    curl: f32,
    down: f32,
    surge: bool,
}

impl Flow {
    fn add(&mut self, f: &[f32], p: [f32; 3], height: f32) {
        let (x, z) = (p[0] - f[0], p[2] - f[1]);
        let (radius, power) = (f[2], f[3]);
        let r2 = x * x + z * z;
        match f[7] as i32 {
            0 => {
                if r2 >= radius * radius {
                    return;
                }
                // Same finite core, radial entrainment and handedness as water.comp.
                let core = 0.19 * radius;
                let s2 = r2 / (core * core);
                let t = ((1.0 - r2.sqrt() / radius) / 0.4).clamp(0.0, 1.0);
                let k = t * t * (3.0 - 2.0 * t) / (core * (1.0 + s2));
                self.u[0] += k * (-2.0 * power * z - 1.6 * power.abs() * x);
                self.u[1] += k * (2.0 * power * x - 1.6 * power.abs() * z);
                self.curl += 2.0 * power * k / (1.0 + s2);
                self.down += power.abs() * (1.0 - s2).max(0.0);
            }
            1 => {
                // Local preview, travelling pulse with a compensating trough.
                let across = (x * f[5] - z * f[4]).abs() / radius;
                let a = (x * f[4] + z * f[5] - f[6]) / (0.21 * radius).max(0.65);
                if across > 1. || a.abs() > 3. {
                    return;
                }
                let t = ((1.0 - across) / 0.38).clamp(0., 1.);
                let speed = power * (1.0 - 2.0 * a * a) * (-a * a).exp() * t * t * (3. - 2. * t);
                for i in 0..2 {
                    self.u[i] += f[4 + i] * speed;
                }
                self.surge = true;
            }
            2 => {
                // Only wet columns actually raised by the world event may
                // entrain plants. Height is measured from the original sea.
                let rise = height - f[6];
                if rise <= 0.08 || x.abs() > 24.5 || z.abs() > 24.5 {
                    return;
                }
                let c = (9.81 * rise).sqrt().min(10.);
                for i in 0..2 {
                    self.u[i] += f[4 + i] * c;
                }
                self.surge = true;
            }
            _ => {
                // A plunging jet spreads radially after it meets the pool.
                if r2 >= radius * radius || (height - f[6]).abs() > 1.0 {
                    return;
                }
                let s = power * (1.0 - r2 / (radius * radius)) / r2.sqrt().max(0.1);
                self.u[0] += s * x;
                self.u[1] += s * z;
            }
        }
    }
}

impl Plant {
    fn seed(s: &[f32], tick: u32) -> Self {
        let seed = s[4];
        let scatter = if s[3] == 1. { 0.19 } else { 0.30 };
        let p = [
            s[0] + 0.5 + scatter * (seed * 61.).sin(),
            s[2],
            s[1] + 0.5 + scatter * (seed * 42.).cos(),
        ];
        let kind = s[3] as u8;
        Self {
            p,
            old: p,
            anchor: p,
            v: [0.; 2],
            bend: [0.; 2],
            angle: seed * TAU,
            spin: 0.,
            load: 0.,
            depth: 0.,
            fallen: 0.,
            seen: tick,
            kind,
            seed,
            light: s[5],
            habitat: s[6],
            flower: s[7] > 0.,
            rooted: kind != DUCKWEED,
            gone: false,
        }
    }

    fn step(&mut self, waves: &Waves, fields: &[f32]) -> bool {
        self.old = self.p;
        let Some((h, mut drift)) = waves.surface(self.p[0], self.p[2]) else {
            return false;
        };
        let mut flow = Flow::default();
        for f in fields.chunks_exact(8) {
            flow.add(f, self.p, h);
        }
        // A receding surge can drop several blocks in a single map update.
        // Follow it back to this basin, but never jump to another vertical pool.
        if !flow.surge && (self.p[1] - h).abs() > 1.3 && (self.anchor[1] - h).abs() > 1.3 {
            return false;
        }
        if self.rooted && (self.anchor[1] - h).abs() > 1.3 && !flow.surge {
            return false;
        }
        for k in 0..2 {
            drift[k] += flow.u[k];
            drift[k] = drift[k].clamp(-12., 12.);
        }
        let speed = drift[0].hypot(drift[1]);
        let reed = self.kind == REED;
        if self.rooted {
            // Drag scales with speed squared. Accumulate strain over time,
            // relaxing after a weak splash. Reeds resist more than lily stems.
            let strength = if reed { 2.65 } else { 1.38 } * (0.83 + 0.34 * self.seed);
            let lift = (h - self.anchor[1]).max(0.);
            let stress =
                (speed * speed + lift * lift * 2.0 + flow.down * flow.down) / (strength * strength);
            self.load = (self.load + DT * (stress - 0.8) * 4.0).clamp(0., 1.0);
            if self.load >= 1.0 {
                self.rooted = false;
            }
        }
        for i in 0..2 {
            let axis = i * 2;
            let drag = if self.kind == DUCKWEED { 0.52 } else { 0.29 };
            let spring = if self.rooted {
                if reed {
                    65.
                } else {
                    32.
                }
            } else {
                0.
            };
            self.v[i] +=
                (drift[i] - self.v[i]) * drag + (self.anchor[axis] - self.p[axis]) * spring * DT;
            self.bend[i] += (drift[i] / (1. + speed) - self.bend[i]) * 0.27;
        }
        let torque = (flow.curl + (self.seed - 0.5) * speed * 0.9).clamp(-6., 6.);
        self.spin += (torque - self.spin) * 0.27;
        self.angle += DT * self.spin;
        if !self.rooted {
            if reed {
                self.fallen = (self.fallen + DT * 2.4).min(1.0);
            }
            self.depth = (self.depth + DT * (1.32 * flow.down - 0.26)).max(0.);
            if self.depth > 0.85 {
                self.gone = true;
                return false;
            }
        }
        // Axis-separated contact lets rafts slide along a bank. Subdivide so
        // a diagonal hit cannot jump across a narrow corner or a dry cell.
        let steps = 1 + (DT * self.v[0].abs().max(self.v[1].abs()) / 0.14) as usize;
        for _ in 0..steps {
            for i in 0..2 {
                let axis = i * 2;
                let mut next = self.p;
                next[axis] += DT * self.v[i] / steps as f32;
                if self.rooted {
                    let reach = if reed { 0.07 } else { 0.30 };
                    next[axis] =
                        next[axis].clamp(self.anchor[axis] - reach, self.anchor[axis] + reach);
                }
                let mut edge = next;
                edge[axis] += 0.12 * self.v[i].signum();
                if waves
                    .surface(edge[0], edge[2])
                    .is_some_and(|(y, _)| (h - y).abs() < if flow.surge { 5.0 } else { 0.8 })
                {
                    self.p = next;
                } else {
                    self.v[i] = 0.;
                }
            }
        }
        self.p[1] = waves.surface(self.p[0], self.p[2]).map_or(h, |q| q.0);
        true
    }
}

impl Plants {
    pub(super) fn step(
        &mut self,
        waves: &Waves,
        seeds: &[f32],
        fields: &[f32],
        out: &mut [f32],
    ) -> Option<usize> {
        let origin = waves.origin();
        self.tick = self.tick.wrapping_add(1);
        let shift = [0, 1].map(|i| (self.origin[i] as i64 - origin[i] as i64) as f32);
        self.origin = origin;
        self.bodies.retain(|_, b| {
            for i in 0..2 {
                b.p[i * 2] += shift[i];
                b.anchor[i * 2] += shift[i];
            }
            // Keep removed roots around the edge of the moving patch. A
            // swallowed plant stays gone when a chunk is rebuilt in place.
            [0, 2].iter().all(|&a| (-20.0..52.0).contains(&b.anchor[a]))
        });
        for s in seeds.chunks_exact(8) {
            let key = [
                origin[0].checked_add(s[0] as i32)?,
                s[2].floor() as i32,
                origin[1].checked_add(s[1] as i32)?,
            ];
            if let Some(b) = self.bodies.get_mut(&key) {
                b.seen = self.tick;
                b.light = s[5];
            } else if self.bodies.len() < LIMIT {
                self.bodies.insert(key, Plant::seed(s, self.tick));
            }
        }
        let surge = fields.chunks_exact(8).find(|f| f[7] == 2.);
        let mut faces = 0;
        // Pack the fine patch first. The outer ring moves with the same
        // solver but needs only one quad per layer. Each body steps once.
        let mut near = 0;
        for fine in [true, false] {
            for b in self.bodies.values_mut() {
                let close = (b.anchor[0] - 16.).abs().max((b.anchor[2] - 16.).abs()) < 16.;
                if close != fine || b.gone {
                    continue;
                }
                // The original surface can be temporarily hidden by flood blocks.
                // Otherwise a missing seed (e.g. a biome edit) removes every layer,
                // including loose rafts. Preserve the key for subsequent remeshes.
                if self.tick.wrapping_sub(b.seen) > 2
                    && !surge.is_some_and(|f| {
                        (b.anchor[0] - f[0]).abs() < 24.5 && (b.anchor[2] - f[1]).abs() < 24.5
                    })
                {
                    continue;
                }
                let held = b.rooted;
                let visible = b.step(waves, fields);
                if held && !b.rooted {
                    self.torn = self.torn.saturating_add(1);
                }
                if b.gone {
                    self.swallowed = self.swallowed.saturating_add(1);
                }
                if !visible {
                    continue;
                }
                let layers = if b.kind == REED || b.flower { 3 } else { 1 };
                for layer in 0..layers {
                    let base = 4 + faces * 16;
                    out.get_mut(base..base + 16)?.copy_from_slice(&[
                        b.p[0],
                        b.p[1],
                        b.p[2],
                        b.seed + layer as f32,
                        b.angle,
                        b.bend[0],
                        b.bend[1],
                        b.depth,
                        b.kind as f32,
                        b.light,
                        b.habitat,
                        b.fallen,
                        b.old[0],
                        b.old[1],
                        b.old[2],
                        b.angle - DT * b.spin,
                    ]);
                    faces += 1;
                }
            }
            if fine {
                near = faces;
            }
        }
        out.get_mut(..4)?.copy_from_slice(&[
            self.torn as f32,
            self.swallowed as f32,
            self.bodies.len() as f32,
            near as f32,
        ]);
        Some(faces)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn pool(origin: [i32; 2], current: f32, height: f32) -> Waves {
        let mut w = Waves::default();
        let mut layout = vec![0.0; 3072];
        layout[..1024].fill(height);
        layout[1024..2048].fill(current);
        for z in 0..32 {
            layout[z * 32 + 24] = f32::NEG_INFINITY;
        }
        w.map(origin, &layout);
        w
    }
    const PAD: [f32; 8] = [16., 16., 7.9, 0., 0.34, 240., 3968., 1.];
    #[test]
    fn duckweed_crosses_cells_and_stops_at_a_dry_bank() {
        let mut raft = PAD;
        raft[3] = 2.;
        raft[7] = 0.;
        let mut p = Plants::default();
        let mut out = [0.; 20];
        let w = pool([0; 2], 0.35, 7.9);
        for _ in 0..150 {
            assert_eq!(p.step(&w, &raft, &[], &mut out), Some(1));
        }
        assert!(out[4] > 23.6 && out[4] < 24.);
        assert_eq!(p.bodies.len(), 1);
    }
    #[test]
    fn roots_hold_in_a_weak_current_and_tear_in_runup() {
        let mut reed = PAD;
        reed[3] = 1.;
        reed[7] = 0.;
        let mut p = Plants::default();
        let mut out = [0.; 52];
        let mut w = pool([0; 2], 0.08, 7.9);
        for _ in 0..50 {
            p.step(&w, &reed, &[], &mut out).unwrap();
        }
        assert_eq!(p.torn, 0);
        let x = out[4];
        let flood = [16., 16., 9., 0., 1., 0., 8., 2.];
        // An event on the other side of a wall must not pull a still column.
        for _ in 0..8 {
            p.step(&w, &reed, &flood, &mut out).unwrap();
        }
        assert_eq!(p.torn, 0);
        w = pool([0; 2], 0., 11.);
        for _ in 0..15 {
            p.step(&w, &[], &flood, &mut out).unwrap();
        }
        assert!(out[4] > x + 2. && out[15] > 0.95);
        assert_eq!(p.torn, 1);
        w = pool([0; 2], 0., 7.9);
        for _ in 0..20 {
            assert_eq!(p.step(&w, &reed, &[], &mut out), Some(3));
        }
        assert_eq!(out[5], 7.9);
        assert!(!p.bodies.values().next().unwrap().rooted);
    }
    #[test]
    fn vortex_has_handedness_and_submerges_the_whole_flower_once() {
        for sign in [1., -1.] {
            let w = pool([0; 2], 0., 7.9);
            let mut p = Plants::default();
            let mut out = [0.; 52];
            let f = [14., 16.5, 8., 3.8 * sign, 0., 0., 0., 0.];
            assert_eq!(p.step(&w, &PAD, &f, &mut out), Some(3));
            assert!((out[6] - out[18]) * sign > 0.);
            let mut dipped = false;
            for _ in 0..100 {
                p.step(&w, &PAD, &f, &mut out).unwrap();
                dipped |= out[11] > 0.1;
            }
            assert!(dipped);
            assert_eq!((p.torn, p.swallowed), (1, 1));
            assert_eq!(p.step(&w, &PAD, &[], &mut out), Some(0));
        }
    }
    #[test]
    fn wave_preview_and_jet_move_rafts_in_their_own_direction() {
        let w = pool([0; 2], 0.0, 7.9);
        let mut raft = PAD;
        raft[3] = 2.;
        raft[7] = 0.;
        let mut p = Plants::default();
        let mut out = [0.; 20];
        p.step(&w, &raft, &[], &mut out).unwrap();
        let (x, z) = (out[4], out[6]);
        let jet = [x + 0.5, z, 1.3, 1.5, 0., 0., 7.9, 3.];
        for _ in 0..8 {
            p.step(&w, &raft, &jet, &mut out).unwrap();
        }
        assert!(out[4] < x - 0.18 && (out[6] - z).abs() < 0.001);
        let pulse = [x, z - 3., 8., 3., 0., 1., 3., 1.];
        p.step(&w, &raft, &pulse, &mut out).unwrap();
        assert!(out[6] > z + 0.05);
    }
    #[test]
    fn biome_edits_remove_unrooted_rafts_too() {
        let w = pool([0; 2], 0.1, 7.9);
        let mut raft = PAD;
        raft[3] = 2.;
        raft[7] = 0.;
        let mut p = Plants::default();
        let mut out = [0.; 20];
        assert_eq!(p.step(&w, &raft, &[], &mut out), Some(1));
        for _ in 0..2 {
            assert_eq!(p.step(&w, &[], &[], &mut out), Some(1));
        }
        assert_eq!(p.step(&w, &[], &[], &mut out), Some(0));
    }
    #[test]
    fn fringe_advects_on_both_sides_without_increasing_wave_resolution() {
        let mut w = pool([0; 2], 0., 7.9);
        let mut map = vec![0.; 64 * 64 * 3];
        for c in map.chunks_exact_mut(3) {
            c.copy_from_slice(&[7.9, 1., 0.]);
        }
        w.fringe(&map);
        let mut seeds = Vec::new();
        for x in [-12., 40.] {
            let mut s = PAD;
            s[0] = x;
            s[3] = 2.;
            s[7] = 0.;
            seeds.extend(s);
        }
        let mut p = Plants::default();
        let mut out = [0.; 36];
        for _ in 0..40 {
            assert_eq!(p.step(&w, &seeds, &[], &mut out), Some(2));
        }
        assert_eq!(out[3], 0.);
        assert!(out[4].min(out[20]) > -10. && out[4].max(out[20]) > 42.);
        assert!(w.surface(48., 0.).is_none());
    }
    #[test]
    fn moving_the_grid_keeps_world_position_and_layer_identity() {
        let mut p = Plants::default();
        let mut out = [0.; 52];
        let a = pool([28999960, -28999960], 0., 7.9);
        p.step(&a, &PAD, &[], &mut out).unwrap();
        let x = out[4];
        let b = pool([28999964, -28999960], 0., 7.9);
        let mut shifted = PAD;
        shifted[0] -= 4.;
        assert_eq!(p.step(&b, &shifted, &[], &mut out), Some(3));
        assert_eq!(p.bodies.len(), 1);
        assert!((out[4] + 4. - x).abs() < 0.0001);
        assert_eq!(out[4], out[20]);
    }
}
