#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:projection.glsl>
#include <physicsbruhh:water_frame.glsl>

uniform samplerBuffer WaterMesh;

layout(location = 0) out vec3 fromCamera;
layout(location = 1) out vec3 facing;
layout(location = 2) out vec4 waterTint;
layout(location = 3) out vec4 current;
layout(location = 4) out vec2 disc;
layout(location = 5) out vec4 habitat; // sediment, warmth, swell, fall distance

vec3 biome(int code) {
    return vec3((code >> 20) & 15, (code >> 16) & 15, (code >> 12) & 15) / 15.0;
}

float normalComponent(int packedValues, vec2 st) {
    vec4 n = vec4((ivec4(packedValues) >> ivec4(0,6,12,18)) & 63) / 31.0 - 1.0;
    return mix(mix(n.x,n.y,st.y),mix(n.w,n.z,st.y),st.x);
}

void main() {
    int face = gl_VertexIndex / 4, k = gl_VertexIndex % 4;
    vec2 st = vec2(k >= 2 ? 1.0 : 0.0, (k == 1 || k == 2) ? 1.0 : 0.0);
#ifdef WATER_CUT
    int cut = face % (WATER_CUT * WATER_CUT);
    face /= WATER_CUT * WATER_CUT;
    st = (st + vec2(cut % WATER_CUT, cut / WATER_CUT)) / float(WATER_CUT);
#endif
    vec4 root = texelFetch(WaterMesh, 0);
    if (root.w > 0.0) {
        // Indexed surface net. All positions, normals and aeration come from the simulated fluid.
        int vertex = int(root.w) + 2 * int(texelFetch(WaterMesh, 1 + face)[k]);
        vec4 pt = texelFetch(WaterMesh, vertex);
        vec4 n = texelFetch(WaterMesh, vertex + 1);
        int packedLight = int(n.w);
        fromCamera = vec3(ivec3(root.xyz) - EyeBlock.xyz) + pt.xyz + Offset.xyz;
        facing = n.xyz;
        current = vec4(0, 0, 6, float(packedLight & 15) / 15.0);
        waterTint = vec4(0.23, 0.46, 0.74, float((packedLight >> 4) & 15) / 15.0);
        habitat = vec4(biome(packedLight << 4), pt.w);
        disc = vec2(0);
        gl_Position = ProjMat * WaterView * vec4(fromCamera, 1.0);
        return;
    }
    ivec3 origin = ivec3(root.xyz) * 16;
    vec3 base = vec3(origin - EyeBlock.xyz);
    vec4 info = texelFetch(WaterMesh, 1 + face * 2);
    vec4 h = texelFetch(WaterMesh, 2 + face * 2);
    disc = vec2(0);
    habitat = vec4(0.0, 0.5, 0.0, 0.0);
    if (info.x < 0.0) {
        // A drop is a camera-facing ellipse stretched along its projected velocity.
        disc = st * 2.0 - 1.0;
        vec2 speed = (mat3(WaterView) * info.yzw).xy;
        vec2 axis = length(speed) < 0.001 ? vec2(0, 1) : normalize(speed);
        vec2 corner = disc.x * vec2(axis.y, -axis.x) + disc.y * axis * (1.0 + 2.5 * length(speed));
        fromCamera = base + h.xyz + Offset.xyz + transpose(mat3(WaterView)) * vec3(corner * h.w, 0);
        facing = vec3(0, 1, 0);
        current = vec4(0, 0, -1, 0);
        waterTint = vec4(0.35, 0.65, 0.8, 1);
    } else {
        int bits = int(info.x), kind = (bits >> 8) & 7, rgb = int(info.y), light = int(info.z) & 255, flow = int(info.w);
        vec2 block = vec2(bits & 15, (bits >> 4) & 15);
        float u = st.x, v = st.y;
        ivec4 encoded = ivec4(h);
        bool surge = info.z >= 512.0;
        vec4 offsets = vec4(encoded & 4095);
        h = float(bits >> 11) + (surge ? (offsets - 2048.0) / 192.0 : offsets / 4095.0);
        habitat.xyz = mix(mix(biome(encoded.x), biome(encoded.y), v), mix(biome(encoded.w), biome(encoded.z), v), u);
        habitat.w = float(flow >> 16);
        if (kind >= 6) {
            // Plants are bent, subdivided geometry in the near field. Their
            // roots follow the same displaced surface as the water below.
            float seed = fract(info.y);
            float layer = floor(info.y);
            float a = 6.2831853 * seed + (kind==7 ? layer*2.09 : 0.0);
            vec2 axis = vec2(cos(a),sin(a));
            vec2 local = st*2.0-1.0;
            vec2 centre = vec2(0.5) + 0.13*vec2(sin(seed*61.0),cos(seed*42.0));
            vec2 drift = (vec2(flow & 255,(flow>>8)&255)-128.0)/127.0;
            float radius = 0.18 + 0.155*fract(seed*17.53);
            vec2 at = centre + mat2(axis,vec2(-axis.y,axis.x))*local*radius;
            float above = 0.014+0.016*dot(local,local);
            if (kind == 7) {
                at = centre + axis*local.x*0.36;
                above = st.y*(0.48+0.46*fract(seed*137.1))-0.07;
                at.x += 0.085*st.y*st.y*sin(a+Offset.w*1.6);
            } else {
                if (layer>0.0) {
                    float scale = layer<1.5 ? 0.46 : 0.31;
                    at = centre + mat2(axis,vec2(-axis.y,axis.x))*(scale*local-vec2(0.13,0.07))*radius;
                    above=0.035+0.026*(layer-1.0)+radius*length(local)*(0.08+0.13*layer);
                }
                at += 0.035*drift*sin(Offset.w*1.5+a) + 0.01*axis*sin(Offset.w*1.1+a);
            }
            vec3 leaf = base + vec3(block.x+at.x, mix(mix(h.x,h.y,at.y),mix(h.w,h.z,at.y),at.x), block.y+at.y);
            vec2 uv = (leaf.xz-Grid.xz)/float(EyeBlock.w);
            float wave = Grid.w < 0.0 ? 0.0 : gridBlend(leaf,uv)*heightOf(texture(WaterWaves,uv));
            float fade = 1.0 - smoothstep(12.0,17.0,length(leaf+Offset.xyz));
#ifdef WATER_CUT
            leaf.y += above + fade*(wave + swell(worldPhase(leaf),habitat.xyz).x*Sky.a);
#else
            leaf.y += above;
#endif
            disc = local;
            facing = vec3(0,1,0);
            current = vec4(seed,info.y,float(kind+1),float(light & 15)/15.0);
            waterTint = vec4(0,0,0,float(light >> 4)/15.0);
            fromCamera = leaf + Offset.xyz;
            gl_Position = ProjMat*WaterView*vec4(fromCamera,1);
            return;
        }
        vec2 xz = st;
        float y = mix(mix(h.x, h.y, v), mix(h.w, h.z, v), u);
        float lift = 1.0;
        facing = vec3(-mix(h.w - h.x, h.z - h.y, v), 1.0, -mix(h.y - h.x, h.z - h.w, u));
        if (surge && kind == 0) {
            vec2 slope = vec2(normalComponent(rgb,st),normalComponent(flow,st));
            facing = vec3(slope.x,sqrt(max(0.018,1.0-dot(slope,slope))),slope.y);
            habitat.w = 0.0;
            rgb = 0x3f76e4;
            disc = vec2(1.0, y - float(bits >> 11) + float(int(info.z) >> 10));
        }
        if (kind == 1) {
            facing = vec3(0, -1, 0);
            lift = 0.0;
        } else if (kind >= 2) {
            // Side tops follow the same displaced edge as the horizontal face.
            if (kind == 2) { xz = vec2(0, 1.0 - v); facing = vec3(-1, 0, 0); }
            if (kind == 3) { xz = vec2(1, v);       facing = vec3( 1, 0, 0); }
            if (kind == 4) { xz = vec2(v, 0);       facing = vec3(0, 0, -1); }
            if (kind == 5) { xz = vec2(1.0 - v, 1); facing = vec3(0, 0,  1); }
            lift = 1.0 - u;
            if (habitat.w > 0.0) habitat.w -= y - float(bits >> 11);
        }
        vec3 rel = base + vec3(block.x + xz.x, y, block.y + xz.y);
#ifdef WATER_CUT
        vec3 top = vec3(rel.x, base.y + (kind >= 2 ? mix(h.x, h.y, v) : y), rel.z);
        vec2 uv = (top.xz - Grid.xz) / float(EyeBlock.w);
        float wave = Grid.w < 0.0 ? 0.0 : gridBlend(top, uv) * heightOf(texture(WaterWaves, uv));
        // At a waterfall the bottom of the block above is fixed. Keep that joint closed.
        float depth = fract(top.y + 0.0001);
        lift *= smoothstep(0.0, 0.28, depth) * (1.0 - smoothstep(0.90, 0.999, depth));
        float fade = 1.0 - smoothstep(12.0, 17.0, length(top + Offset.xyz));
        // At the outer LOD boundary displacement has already gone to zero.
        float wind = swell(worldPhase(top), habitat.xyz).x;
        if (surge) wave = clamp(wave, -0.15, 0.15);
        rel.y += lift * fade * (wave + wind * Sky.a);
        if (kind >= 2 && habitat.w > 0.0) {
            // Round free falling edges, leaving all four joints of the block fixed.
            float travel = sqrt(0.2 * (habitat.w + 0.15)) - Offset.w;
            float pulse = 0.056 + 0.026 * sin(18.0 * travel + dot(worldPhase(rel), vec2(3.0, 4.0)));
            rel += facing * (pulse * fade * 16.0 * u * (1.0 - u) * v * (1.0 - v));
        }
#endif
        if (kind >= 2) rel -= facing * 0.001;
        fromCamera = rel + Offset.xyz;
        waterTint = vec4(vec3((rgb >> 16) & 255, (rgb >> 8) & 255, rgb & 255) / 255.0, float(light >> 4) / 15.0);
        vec2 drift = (vec2(flow & 255, (flow >> 8) & 255) - 128.0) / 127.0;
        // A temporary layer's block state describes its thickness only.
        // Derive the motion of the froth from the reconstructed slope.
        if (surge && kind == 0) drift = normalize(facing).xz;
        current = vec4(drift, float(kind), float(light & 15) / 15.0);
    }
    gl_Position = ProjMat * WaterView * vec4(fromCamera, 1.0);
}
