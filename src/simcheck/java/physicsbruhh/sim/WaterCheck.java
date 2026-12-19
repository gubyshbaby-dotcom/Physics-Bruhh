package physicsbruhh.sim;

import java.nio.ByteBuffer;
import static physicsbruhh.sim.WaterSurface.*;

final class WaterCheck {
    private static final ByteBuffer pixels = ByteBuffer.allocate(N * N * 4);

    private static void pools(WaterSurface s, int x, int z, int eye) {
        s.begin(x, eye, z);
        for (int j = -8; j < 8; j++) for (int i = -10; i < 10; i++) {
            if (i == 1) continue;
            s.put(i, 3.9f, j);
            s.put(i, 12.9f, j);
        }
        s.commit();
    }

    private static int energy(WaterSurface s, int x, int z) {
        int start = ((z - s.z()) * N + x - s.x()) * CELLS;
        int e = 0;
        for (int j = 0; j < CELLS; j++) for (int i = 0; i < CELLS; i++) {
            int p = (start + j * N + i) * 4;
            e += Math.abs((pixels.get(p + 1) & 255) - 128);
        }
        return e;
    }

    static void run() {
        scenarios(new WaterSurface());
        if (!NativeSim.available()) return;
        flood();
        drain();
        receivingWater();
        storm();
        try (NativeWater rust = new NativeWater()) {
            System.out.println("Rust surface and free streams:");
            WaterSurface s = new WaterSurface();
            s.use(rust);
            scenarios(s);
            s.begin(0,8,0);
            for (int x=1;x<18;x++) {
                s.put(x,7.9f,2);
                s.put(x,7.9f,4);
            }
            s.put(17,7.9f,1);
            s.withdrawal(1,7,2,1,3.13f);
            s.commit();
            SimCheck.check("outlet accelerates the connected channel around a bend, dam stays still",
                    s.flow(2,2,false)<s.flow(16,2,false) && s.flow(16,2,false)<0
                    && s.flow(17,1,true)>0 && s.flow(2,4,false)==0,"");
            JetCheck.nativeJets(rust);
            plants(rust);
        }
    }

    private static void receivingWater() {
        var grid=new NativeBasin(8);
        for (int i=0;i<8;i++) grid.cell(i,0,0);
        // A west/east channel, with a hole in the floor at its far end.
        // Cell 7 is isolated. The incoming jet points east.
        grid.cell(1,128,Integer.toUnsignedLong(Float.floatToIntBits(5)));
        for (int i=0;i<5;i++) grid.link(i,3,i+1);
        grid.link(5,0,6);
        grid.step(8);
        SimCheck.check("impact transfers momentum, the front has finite speed",
                grid.amount(2)>grid.amount(0) && grid.amount(0)>0 && grid.amount(3)==0,"");
        boolean bounded=true;
        for (int t=0;t<150;t++) {
            grid.step(8);
            int sum=0;
            for (int i=0;i<8;i++) {
                int n=grid.amount(i);
                bounded &= n>=0 && n<=128;
                sum+=n;
            }
            bounded &= sum==128 && grid.amount(7)==0;
        }
        SimCheck.check("fractional water crosses the channel, descends and stays inside the walls",
                bounded && grid.amount(6)>64,"in pit "+grid.amount(6)+"/128");
    }

    private static void drain() {
        try (var grid=new NativeDrain(1,1)) {
            int volume=0;
            for (int tick=0;tick<200;tick++) volume+=grid.sideDischarge(NativeBasin.FULL/4);
            SimCheck.check("quarter-wet side opening integrates 10 s of discharge",
                    volume==292 && Math.abs(grid.centre()-0.1f)<0.001f
                            && Math.abs(grid.speed()-1.4765f)<0.001f,"volume "+volume);
            SimCheck.check("dry port supplies no jet",grid.sideDischarge(0)==0 && grid.speed()==0,"");
        }
        try (var grid=new NativeDrain(1,1)) {
            grid.column(1,1,0,1);
            grid.column(2,1,0,5);
            grid.supply(0,0);
            grid.stepSide();
            SimCheck.check("the upstream waterline sets side speed even with a taller donor",
                    grid.top()==5 && Math.abs(grid.speed()-2.953f)<0.001f,"");
        }
        // Cross zero, negative coordinates, and both edges of the old patch.
        // The channel is one block deep, so a premature debit could cut it.
        try (var grid=new NativeDrain(-17,-1)) {
            int removed=0;
            boolean gateway=true;
            for (int tick=0;tick<6000;tick++) {
                grid.step(true);
                if (grid.needsChunk()) {
                    int cx=grid.chunkX(),cz=grid.chunkZ();
                    gateway &= !grid.ready();
                    for (int i=0;i<256;i++) {
                        int x=cx*16+i%16,z=cz*16+i/16;
                        int depth=z==-1 && Math.abs(x)<=200 ? 1 : z==-3 ? 9 : 0;
                        grid.column(x,z,0,depth);
                    }
                    grid.supply(cx,cz);
                }
                if (grid.exhausted()) break;
                if (grid.ready()) {
                    if (grid.z()!=-1 || grid.x()==-17 && removed!=400) gateway=false;
                    grid.debit();
                    removed++;
                }
            }
            SimCheck.check("drain across 26 chunks without disconnecting the inlet or crossing dry land",
                    gateway && removed==401 && grid.exhausted(),"transferred "+removed);
        }
        try (var grid=new NativeDrain(1,1)) {
            grid.column(1,1,0,3);
            grid.column(2,1,2,3);
            grid.column(3,1,0,6);
            grid.supply(0,0);
            grid.step(true);
            float fast=grid.speed();
            SimCheck.check("head crosses a submerged sill",grid.x()==3 && !grid.ready() && grid.columns()==3,"");
            grid.column(2,1,0,0);
            grid.supply(0,0);
            grid.step(true);
            SimCheck.check("placing a dam isolates the pool and reduces discharge",
                    grid.x()==1 && grid.columns()==1 && grid.speed()<fast,"");
            for (int t=0;t<3;t++) grid.step(true);
            SimCheck.check("fractional discharge accumulates to a source",grid.ready(),"");
            grid.debit();
            grid.step(false);
            SimCheck.check("debit removes exactly one level",grid.inletHeight()==2 && !grid.ready(),"");
        }
        // A 7×7 pan, two layers and one extra cell under the opening.
        // Recreate the solver from world columns after every single transfer.
        // Even a plug on the exact tick of a debit must leave the shaft wet
        // until all the water on the raised bottom has reached it.
        int[] height=new int[49];
        java.util.Arrays.fill(height,3);
        int delivered=0;
        for (;delivered<99;delivered++) {
            try (var grid=new NativeDrain(8,8)) {
                for (int i=0;i<height.length;i++) {
                    int bed=i==24 ? 0 : 1;
                    grid.column(5+i%7,5+i/7,bed,height[i]);
                }
                grid.supply(0,0);
                for (int t=0;t<20 && !grid.ready();t++) grid.step(true);
                if (!grid.ready() || grid.inletHeight()!=grid.top()) break;
                int donor=grid.x()-5+7*(grid.z()-5);
                if (height[donor]!=grid.top()) break;
                grid.debit();
                height[donor]--;
            }
        }
        SimCheck.check("reopening a stepped basin after any debit preserves the last wet link",
                delivered==99 && height[24]==0,"delivered "+delivered);
    }

    private static void storm() {
        var hull=ByteBuffer.allocateDirect(28).order(java.nio.ByteOrder.nativeOrder());
        float calm=0,rough=0;
        for (int wind=0;wind<2;wind++) for (int i=0;i<128;i++) {
            hull.asFloatBuffer().put(new float[]{11,4,i*0.17f,0.42f,1,0,wind});
            if (!NativeWater.hull(hull)) throw new AssertionError("boat sampling");
            float h=hull.getFloat(0);
            if (wind==0) calm+=h*h; else rough+=h*h;
        }
        SimCheck.check("ocean hull rides higher waves in a storm", rough>calm*5 && calm>0, "");
    }

    private static void plants(NativeWater rust) {
        WaterSurface s = new WaterSurface();
        s.use(rust);
        s.begin(0, 8, 0);
        for (int j=0; j<BLOCKS; j++) for (int i=0; i<BLOCKS; i++) s.put(i,7.9f,j);
        s.commit();
        var in = ByteBuffer.allocateDirect(64).order(java.nio.ByteOrder.nativeOrder());
        var out = ByteBuffer.allocateDirect(16+3*64).order(java.nio.ByteOrder.nativeOrder());
        in.asFloatBuffer().put(new float[]{16,16,7.9f,0,0.34f,240,3968,1,
                14,16.5f,8,3.8f,0,0,0,0});
        int n = rust.plants(in,1,1,out);
        SimCheck.check("whirlpool moves the lily and petals as one body", n==3
                && out.getFloat(16)==out.getFloat(80) && out.getFloat(24)>out.getFloat(72), "");
        for (int i=0; i<90; i++) rust.plants(in,1,1,out);
        SimCheck.check("submerged lily stays gone when remeshed", rust.plants(in,1,0,out)==0
                && out.getFloat(0)==1 && out.getFloat(4)==1 && out.getFloat(8)==1, "");
        boolean rejected = false;
        try { rust.plants(in,1,0,in.duplicate()); }
        catch (IllegalStateException expected) { rejected = true; }
        SimCheck.check("plant buffers cannot overlap", rejected, "");

        var map=ByteBuffer.allocateDirect(64*64*12).order(java.nio.ByteOrder.nativeOrder());
        for (int i=0;i<64*64;i++) map.putFloat(7.9f).putFloat(1).putFloat(0);
        rust.fringe(map.clear());
        in.asFloatBuffer().put(new float[]{-12,16,7.9f,2,0.34f,240,3968,0,
                                            40,16,7.9f,2,0.31f,240,3968,0});
        for (int i=0;i<40;i++) n=rust.plants(in,2,0,out);
        float a=out.getFloat(16),b=out.getFloat(80);
        SimCheck.check("rafts on both sides of the fine grid follow the outer current",
                n==2 && out.getFloat(12)==0 && Math.min(a,b)>-10 && Math.max(a,b)>42, "");
    }

    private static void flood() {
        NativeFlood grid = new NativeFlood();
        int centre = NativeFlood.COUNT / 2;
        for (int i = 0; i < NativeFlood.COUNT; i++) {
            boolean beach = i % NativeFlood.SIZE >= NativeFlood.HALF + 4;
            grid.bed(i, beach ? 1 : -4);
            grid.fill(i, beach ? 0 : 4);
        }
        SimCheck.check("native world wave starts", grid.begin(false, 9, 5, 1, 0), "");
        float runup = 0, speed = 0, head = 0;
        for (int t = 0; t < 80; t++) {
            if (!grid.advance()) throw new AssertionError("flood step failed");
            runup = Math.max(runup, grid.depth(centre + 7));
            speed = Math.max(speed, grid.x(centre + 6));
            head = Math.max(head, grid.head(centre + 4));
        }
        SimCheck.check("wave crosses a dry bank with forward momentum",
                runup > 0.5 && speed > 1 && head > 2, runup + " m, " + speed + " m/s, head " + head);
        NativeFlood whirl = new NativeFlood();
        whirl.fill(centre, 4);
        whirl.fill(centre+2, 4);
        SimCheck.check("whirlpool draws in and pulls down",
                whirl.begin(true, 8, 3.8f, 0, 0) && whirl.x(centre+2) < -1 && whirl.z(centre+2) > 1
                        && whirl.head(centre) > whirl.head(centre+2), whirl.x(centre+2) + " m/s");
    }

    private static void scenarios(WaterSurface s) {
        pools(s, -16, -16, 5);
        SimCheck.check("water uses the nearest surface", s.level(-0.2, 0) == 3.9f && s.columns() == 304, s.columns() + " columns");
        s.push(1.1, 0, 0.6f, -3f);
        SimCheck.check("dry land cannot wake the grid", !s.moving(), "");
        s.push(-0.5, 0.5, 0.85f, -4f);
        s.tick();
        s.write(pixels);
        int e = energy(s, -1, 0), froth = 0;
        for (int i = 2; i < pixels.limit(); i += 4) froth += pixels.get(i) & 255;
        SimCheck.check("an impact displaces water and makes foam", e > 0 && froth > 0, e + " / " + froth);
        for (int sign : new int[]{1, -1}) {
            pools(s, -16 + sign * 4, -16 - sign * 4, 5);
            s.write(pixels);
            SimCheck.check("translation keeps waves fixed in world coordinates", energy(s, -1, 0) == e, "direction " + sign);
        }
        int reach = 0, leak = 0;
        for (int i = 0; i < 30; i++) {
            s.tick();
            s.write(pixels);
            reach += energy(s, -4, 0);
            leak += energy(s, 2, 0);
        }
        SimCheck.check("waves travel across a pool and stop at the wall", reach > 0 && leak == 0, reach + " / " + leak);
        pools(s, -16, -16, 12);
        s.write(pixels);
        SimCheck.check("a second storey has its own surface", s.level(0, 0) == 12.9f && energy(s, -4, 0) == 0, "");
        for (int i = 0; i < 300; i++) {
            s.push(-1, -1, 0.65f, -5f);
            s.tick();
        }
        s.write(pixels);
        boolean bounded = true;
        for (int i = 1; i < pixels.limit(); i += 4) bounded &= Math.abs((pixels.get(i) & 255) - 128) <= 113;
        SimCheck.check("sustained impacts stay bounded", bounded && energy(s, -1, -1) > 0, "");
        for (int i = 0; i < 120; i++) s.tick();
        s.write(pixels);
        SimCheck.check("quiet water sleeps", !s.moving() && energy(s, -1, -1) == 0, "");

        pools(s,-16,-16,5);
        int single=0, peak=0, wake=0, wall=0;
        for(int t=0;t<45;t++) {
            if(t<12) s.aerate(0.7,0.5,1.0f,0.37f);
            s.tick();
            s.write(pixels);
            int total=0;
            for(int i=0;i<N*N;i++) {
                int air=pixels.get(4*i+2)&255;
                total+=air;
                if(i%N>=18*CELLS) wall+=air;
            }
            if(t==0) single=total;
            if(t==11) peak=total;
            if(t==44) wake=total;
        }
        SimCheck.check("bubble dose accumulates and dissipates without creating waves or crossing a bank",
                peak>single && single>0 && wake>0 && wake<peak && wall==0 && energy(s,0,0)==0,
                single+" -> "+peak+" -> "+wake+" behind wall "+wall);
        s.clear();
        s.begin(-16, 5, -16);
        for (int j = -4; j < 4; j++) for (int i = -10; i < 10; i++) {
            if (i != 3) s.put(i, 3.9f, j, 1, 0);
        }
        s.commit();
        s.push(0, 0, 0.9f, -2f);
        for (int i = 0; i < 18; i++) s.tick();
        s.write(pixels);
        int downstream = 0, upstream = 0, acrossWall = 0;
        for (int i = 0; i < N * N; i++) {
            int amount = pixels.get(4 * i + 2) & 255;
            int x = i % N / CELLS - 16;
            if (x >= 3) acrossWall += amount;
            else if (x >= 1) downstream += amount;
            else if (x < -1) upstream += amount;
        }
        SimCheck.check("foam drifts downstream without crossing dry land", downstream > upstream && acrossWall == 0,
                downstream + " downstream, " + upstream + " upstream, " + acrossWall + " past wall");
    }

    public static void main(String[] args) {
        run();
        if (SimCheck.failures != 0) throw new AssertionError(SimCheck.failures);
    }
}
