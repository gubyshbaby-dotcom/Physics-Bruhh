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

// A single clump can contain several crossed reed blades or a lily and its
// flowers. All layers share a centre and follow the same submerged stem.
void vegetation(vec2 st, vec3 centre, int species, float tag, float angle,
                vec2 bend, float depth, float fallen, int light, vec3 profile) {
    float seed=fract(tag);
    float layer=floor(tag);
    vec2 local=st*2.0-1.0;
    float a=angle+(species==1 ? layer*2.09 : 0.0);
    vec2 axis=vec2(cos(a),sin(a));
    mat2 rotation=mat2(axis,vec2(-axis.y,axis.x));
    float radius=0.18 + 0.155*fract(seed*17.53);
    vec2 offset=rotation*local*radius;
    float above=0.014+0.016*dot(local,local);
    if (species==1) {
        float length=0.60+0.86*fract(seed*137.1);
        // Long blades lean over the water. Vary curvature per fan and
        // keep the root fixed while the exposed tip bends in a gust.
        float arch=0.19+0.54*fract(seed*93.7+layer*0.37);
        float curve=st.y*st.y*arch;
        vec2 down=vec2(-sin(angle),cos(angle));
        offset=axis*local.x*mix(0.50,0.21,fallen);
        offset+=length*st.y*mix(0.50*st.y*bend,down,fallen);
        offset+=(1.0-fallen)*curve*length*(vec2(-axis.y,axis.x)
                  +vec2(0.13+0.2*Weather.x,0.07)*sin(a+Offset.w*1.6));
        above=mix((st.y-0.53*curve*st.y)*length-0.07,0.033+0.025*st.y,fallen);
    } else if (species==2) {
        offset=rotation*local*(0.64+0.51*seed);
        above=0.011+0.004*seed;
    } else if (layer>0.0) {
        float scale=layer<1.5 ? 0.46 : 0.31;
        offset=rotation*(scale*local-vec2(0.13,0.07))*radius;
        above=0.035+0.026*(layer-1.0)+radius*length(local)*(0.08+0.13*layer);
    }
    vec3 leaf=centre+vec3(offset.x,0,offset.y);
#ifdef WATER_CUT
    vec2 uv=(leaf.xz-Grid.xz)/float(EyeBlock.w);
    float wave=Grid.w<0.0 ? 0.0 : gridBlend(leaf,uv)*heightOf(texture(WaterWaves,uv));
    float fade=1.0-smoothstep(12.0,17.0,length(leaf+Offset.xyz));
    if (Weather.z>0.5) wave=0.15*tanh(wave);
    leaf.y+=fade*(wave+swell(worldPhase(leaf),profile).x*Sky.a);
#endif
    leaf.y+=above-depth;
    disc=local;
    facing=vec3(0,1,0);
    habitat=vec4(profile,depth);
    current=vec4(seed,tag,float(7+species),float(light & 15)/15.0);
    waterTint=vec4(0,0,0,float(light >> 4)/15.0);
    fromCamera=leaf+Offset.xyz;
    gl_Position=ProjMat*WaterView*vec4(fromCamera,1);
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
    if (root.w < 0.0) {
#ifndef WATER_CUT
        face+=int(root.y);
#endif
        int begin=1+4*face;
        vec4 pt=texelFetch(WaterMesh,begin);
        vec4 pose=texelFetch(WaterMesh,begin+1);
        vec4 properties=texelFetch(WaterMesh,begin+2);
        vec4 last=texelFetch(WaterMesh,begin+3);
        vec3 centre=mix(last.xyz,pt.xyz,root.x)+vec3(Grid.x,-float(EyeBlock.y),Grid.z);
        vegetation(st,centre,int(properties.x),pt.w,mix(last.w,pose.x,root.x),
                   pose.yz,pose.w,properties.w,int(properties.y),biome(int(properties.z)<<12));
        return;
    }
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
        // Decode before interpolation so crossing a quantization boundary
        // cannot corrupt the air fraction or the other two components.
        int bits = int(pt.w);
        vec3 velocity = (vec3(ivec3(bits >> 6, bits >> 12, bits >> 18) & 63) - 32.0) / 1.8;
        current.xy = velocity.xz;
        habitat = vec4(biome(packedLight << 4), float(bits & 63) / 63.0);
        disc = vec2(0.0,velocity.y);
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
        h = float(bits >> 11) + (surge ? (offsets - 2048.0) / 192.0 : offsets / 1024.0 - 1.0);
        habitat.xyz = mix(mix(biome(encoded.x), biome(encoded.y), v), mix(biome(encoded.w), biome(encoded.z), v), u);
        habitat.w = float(flow >> 16);
        if (kind >= 6) {
            // Distant vegetation and fallback without a native library.
            float seed=fract(info.y);
            vec2 at=vec2(0.5)+(kind==7 ? 0.19 : 0.30)*vec2(sin(seed*61.0),cos(seed*42.0));
            float y=mix(mix(h.x,h.y,at.y),mix(h.w,h.z,at.y),at.x);
            vec3 centre=base+vec3(block.x+at.x,y,block.y+at.y);
            vegetation(st,centre,kind==7 ? 1 : info.y>=3.0 ? 2 : 0,
                       info.y,6.2831853*seed,vec2(0),0.0,0.0,light,habitat.xyz);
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
            float rimHeight = mix(h.x,h.y,v)-float(bits >> 11);
            if (!surge && rimHeight < 0.999) disc.y = lift;
            if (habitat.w > 0.0) habitat.w -= y - float(bits >> 11);
        }
        vec3 rel = base + vec3(block.x + xz.x, y, block.y + xz.y);
#ifdef WATER_CUT
        vec3 top = vec3(rel.x, base.y + (kind >= 2 ? mix(h.x, h.y, v) : y), rel.z);
        vec2 uv = (top.xz - Grid.xz) / float(EyeBlock.w);
        float wave = Grid.w < 0.0 ? 0.0 : gridBlend(top, uv) * heightOf(texture(WaterWaves, uv));
        // At a waterfall the bottom of the block above is fixed. Keep that joint closed.
        float depth = fract(top.y + 0.0001);
        // A continuous surge crosses integer block heights. Suppressing
        // displacement at each crossing imprints horizontal bands on its face.
        if (!surge) lift *= smoothstep(0.0, 0.28, depth) * (1.0 - smoothstep(0.90, 0.999, depth));
        float fade = 1.0 - smoothstep(12.0, 17.0, length(top + Offset.xyz));
        // At the outer LOD boundary displacement has already gone to zero.
        float wind = swell(worldPhase(top), habitat.xyz).x;
        if (surge) wave = 0.15*tanh(wave);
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
