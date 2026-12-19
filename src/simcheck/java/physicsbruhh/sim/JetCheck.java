package physicsbruhh.sim;

import java.util.HashMap;

final class JetCheck implements WaterJet.World {
    private static final int X = 28999990, Z = -28999990;
    private double distance;
    private int hits, wallHits;
    private boolean wall;

    @Override public boolean solid(double x, double y, double z) {
        return wall && x >= X + 1.5 && x <= X + 2.5;
    }
    @Override public boolean pool(double x, double y, double z) { return y <= 0; }
    @Override public void impact(double x, double y, double z, float speed, boolean pool) {
        if (pool) {
            hits++;
            distance = Math.max(distance, x - X);
        } else wallHits++;
    }

    private static boolean closed(JetMesh m) {
        var edges = new HashMap<Long, Integer>();
        for (int i = 0; i < m.vertices * 7; i++) if (!Float.isFinite(m.points[i])) return false;
        for (int i = 0; i < m.quads * 4; i++) {
            int a = m.indices[i], b = m.indices[(i & ~3) + ((i + 1) & 3)];
            if (a == b || a < 0 || a >= m.vertices) return false;
            long edge = (long) Math.min(a, b) << 32 | Math.max(a, b);
            edges.merge(edge, a < b ? 1 : -1, Integer::sum);
        }
        return !edges.isEmpty() && edges.values().stream().allMatch(v -> v == 0);
    }

    private double pour(WaterJet j, float speed) {
        distance = hits = wallHits = 0;
        j.clear();
        for (int tick = 0; tick < 240; tick++) {
            j.emit(X, 4, Z, speed, 0, 0, 6);
            j.step(this);
        }
        return distance;
    }

    static void nativeJets(NativeWater rust) {
        var world = new JetCheck();
        var mesh = new JetMesh();
        NativeWater.Terrain basin = (x, y, z, boxes) -> y < 0 ? -2 : 0;
        for (int tick = 0; tick < 90; tick++) {
            int eye = X + (tick / 12) % 4;
            rust.emit(X - eye, 1, 0, 6, 0, 0);
            rust.jets(eye, 3, Z, 6, false, basin, world, mesh);
        }
        SimCheck.check("native stream travels under gravity at the world border",
                world.hits > 600 && world.distance > 4.5 && world.distance < 7 && closed(mesh),
                world.hits + " splashes, reach " + world.distance);
        int downstream=0,falling=0,air=0;
        boolean valid=true;
        for(int i=0;i<mesh.vertices;i++) {
            int packed=(int)mesh.flow[i];
            if(((packed>>6)&63)>34) downstream++;
            if(((packed>>12)&63)<28) falling++;
            if((packed&63)>2) air++;
            valid &= packed>=0 && packed<1<<24 && Math.abs((packed&63)/63f-mesh.points[i*7+3])<=0.008f;
        }
        SimCheck.check("stream surface carries finite air fraction and projected velocity along the arc",
                valid && air>0 && downstream>0 && falling>0,air+" aerated vertices");
        for (int tick = 0; tick < 60; tick++) rust.jets(X, 3, Z, 6, true, basin, world, mesh);
        SimCheck.check("native jet drains", rust.particles() == 0 && mesh.quads == 0, "");
        world.distance = world.hits = 0;
        for (int tick = 0; tick < 80; tick++) {
            rust.emit(0, 1, 0, 10, 0, 0);
            rust.jets(X, 3, Z, 4, true, (x, y, z, boxes) -> x == X + 2 ? -1 : y < 0 ? -2 : 0, world, mesh);
        }
        SimCheck.check("native jet hits wall", world.wallHits > 100 && world.distance <= 2 && closed(mesh),
                world.wallHits + " hits");

        rust.remove(X, 3, Z, 0);
        world.hits=0;
        int slow=rust.volume(X,3,Z,-2,0,1,0,1,1,1,0,0,-3,0,0,0);
        int fast=rust.volume(X,3,Z,-2,0,1,0,1,1,1,0,0,-6,0,0,0);
        SimCheck.check("discharge changes FLIP volume with head",slow>0 && Math.abs(fast-2*slow)<=1,"");
        for (int t=0;t<30;t++) rust.jets(X,3,Z,4,false,basin,world,mesh);
        SimCheck.check("drain markers fall into the receiving pool and expire",world.hits>0 && rust.particles()==0,"");
        int a = rust.volume(X, 3, Z, 1, -1, 0, 0, 2, 2, 2, 0, 3, 0, 0, 1, 0);
        int b = rust.volume(X, 3, Z, 2, 1, 0, 0, 1, 1, 1, 0, -3, 0, 0, -1, 0);
        int over = rust.volume(X, 3, Z, 3, 0, 0, 0, 6, 6, 6, 0, 0, 0, 0, 0, 0);
        SimCheck.check("native FLIP pours are independent and an oversize pour is rejected",
                a == 1728 && b == 216 && over == 0 && rust.particles() == a+b, a + " + " + b);
        NativeWater.Terrain tank = (x, y, z, boxes) -> y < 0 || y >= 7 || x < X-4 || x >= X+4 || z < Z-4 || z >= Z+4 ? -1 : 0;
        int projected = 0;
        for (int tick = 0; tick < 85; tick++) {
            rust.jets(X + tick%3, 3, Z, 4, false, tank, world, mesh);
            if (rust.divergence() > 0.1 && rust.residual() < rust.divergence()*0.2) projected++;
        }
        SimCheck.check("3D FLIP projects the velocity and keeps a closed volume after rebasing",
                rust.particles() == a+b && projected > 8 && rust.activeCells() > 10 && closed(mesh),
                projected + " projected frames, " + rust.particles() + " markers, " + mesh.quads + " quads");
        rust.remove(X, 3, Z, 2);
        SimCheck.check("undo removes only the last FLIP group", rust.particles() == a, "");
        rust.remove(X, 3, Z, 0);
        SimCheck.check("clear removes all FLIP groups", rust.particles() == 0 && rust.activeCells() == 0, "");
    }

    static void run() {
        var world = new JetCheck();
        var jet = new WaterJet();
        var mesh = new JetMesh();
        double slow = world.pour(jet, 2), fast = world.pour(jet, 6);
        SimCheck.check("a continuous jet travels further under higher pressure", slow > 1 && fast > slow + 2,
                slow + " -> " + fast);
        SimCheck.check("a persistent source replenishes water after impacts", world.hits > 1000 && jet.count() > 0
                && jet.count() < WaterJet.LIMIT, world.hits + " splashes, " + jet.count() + " live");
        for (boolean light : new boolean[]{true, false}) {
            jet.mesh(mesh, X, 3, Z, light);
            SimCheck.check("closed stream surface at the world border, fast=" + light, closed(mesh), mesh.quads + " quads");
        }
        world.wall = true;
        double reach = world.pour(jet, 10);
        SimCheck.check("a high speed jet hits a wall without passing through it",
                world.wallHits > 100 && reach <= 1.5, world.wallHits + " hits, " + reach + " blocks");
        for (int i = 0; i < 120; i++) jet.step(world);
        jet.mesh(mesh, X, 3, Z, false);
        SimCheck.check("removing the source drains the jet", jet.count() == 0 && mesh.quads == 0, "");
    }
}
