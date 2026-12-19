#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:projection.glsl>
#include <minecraft:sample_lightmap.glsl>
#include <physicsbruhh:water_frame.glsl>

uniform sampler2D Sampler2;
#ifndef WATER_FAST
uniform sampler2D SceneSampler;
uniform sampler2D SceneDepthSampler;
#endif

layout(location = 0) in vec3 fromCamera;
layout(location = 1) in vec3 facing;
layout(location = 2) in vec4 waterTint;
layout(location = 3) in vec4 current;
layout(location = 4) in vec2 disc;
layout(location = 5) in vec4 habitat;
layout(location = 0) out vec4 fragColor;

float hash(vec2 p) {
    vec3 q = fract(vec3(p.xyx) * vec3(0.1031, 0.1030, 0.0973));
    q += dot(q, q.yzx + 33.33);
    return fract((q.x + q.y) * q.z);
}

// Interpolated noise and its analytic derivatives for fine capillary ripples.
vec3 ripple(vec2 p, float period) {
    vec2 i = floor(p), f = fract(p);
    vec2 lo = mod(i, period), hi = mod(i + 1.0, period);
    float a = hash(lo), b = hash(vec2(hi.x, lo.y)), c = hash(vec2(lo.x, hi.y)), d = hash(hi);
    vec2 u = f * f * (3.0 - 2.0 * f);
    float crossTerm = a - b - c + d;
    return vec3(a + dot(u, vec2(b - a, c - a)) + crossTerm * u.x * u.y,
                6.0 * f * (1.0 - f) * (vec2(b - a, c - a) + crossTerm * u.yx));
}

#ifndef WATER_FAST
vec3 scenePoint(mat4 inv, vec2 uv) {
    float z = texture(SceneDepthSampler, uv).r;
    vec4 p = inv * vec4(uv * 2.0 - 1.0, Sun.w > 0.5 ? z : z * 2.0 - 1.0, 1.0);
    return p.xyz / max(1e-6, p.w);
}

float sceneZ(mat4 inv, vec2 uv) {
    return -scenePoint(inv, uv).z;
}

// Narrow bands where a rippled surface would focus sunlight. Evaluate on the receiver,
// not the water, so the bottom stays fixed as the eye moves.
float caustics(vec2 pos, float time) {
    vec2 p = pos * 2.0;
    vec3 n = ripple(p + vec2(0.27, -0.23) * time, 2048.0);
    vec3 m = ripple(p * 1.5 + 0.24 * n.yz + vec2(-0.19, 0.29) * time, 3072.0);
    float line = abs(n.x + m.x - 1.0);
    return 0.34 * exp(-line * 14.0) + 0.14 * exp(-abs(m.x - 0.46) * 24.0) - 0.08;
}

vec2 projectUV(vec3 p) {
    vec4 clip = ProjMat * vec4(p, 1.0);
    return 0.5 + 0.5 * clip.xy / max(clip.w, 1e-5);
}

float border(vec2 uv) {
    vec2 d = abs(uv - 0.5);
    return 1.0 - smoothstep(0.425, 0.498, max(d.x, d.y));
}

// Short, exponentially spaced screen-space reflection ray. Reject foreground discontinuities
// and fade to the environment where the reflected object is outside the picture.
vec4 reflected(mat4 inv, vec3 point, vec3 dir, float roughness) {
    float stepSize = 0.12;
    float t = stepSize;
    for (int i = 0; i < 9; i++) {
        vec3 p = point + dir * t;
        if (p.z > -0.08) break;
        vec2 uv = projectUV(p);
        if (border(uv) <= 0.0) break;
        float delta = -p.z - sceneZ(inv, uv);
        if (delta > 0.0) {
            if (delta > 0.18 + stepSize) break;
            float lo = t - stepSize, hi = t;
            for (int j = 0; j < 3; j++) {
                float mid = 0.5 * (lo + hi);
                vec3 probe = point + dir * mid;
                if (-probe.z > sceneZ(inv, projectUV(probe))) hi = mid;
                else lo = mid;
            }
            vec3 hit = point + dir * hi;
            uv = projectUV(hit);
            float confidence = border(uv) * (1.0 - smoothstep(0.12, 0.38 + 0.12 * stepSize, abs(-hit.z - sceneZ(inv, uv))));
            // Fade before the last ray step. A small projected cone filters
            // distant silhouettes on rough water without blurring the bed.
            confidence *= 1.0 - smoothstep(6.0, 13.0, hi);
            vec2 tap = vec2(0.64,1.0) * min(2.4, roughness*hi*55.0/max(-hit.z,0.5))
                    / vec2(textureSize(SceneSampler,0));
            vec3 c = texture(SceneSampler,uv).rgb;
            vec3 a = texture(SceneSampler,uv+tap).rgb;
            vec3 b = texture(SceneSampler,uv-tap).rgb;
            return vec4(0.5*c*c+0.25*(a*a+b*b), confidence);
        }
        stepSize *= 1.62;
        t += stepSize;
    }
    return vec4(0.0);
}
#endif

// Single-scattering GGX for the sun disc. Smith masking limits the
// elongated path of reflected light at grazing angles. Work in linear light.
float sunDisc(vec3 N, vec3 V, vec3 L, float nv, float alpha) {
    float nl = max(dot(N,L),0.0);
    if (nl <= 0.0) return 0.0;
    vec3 H = normalize(V + L);
    float nh = clamp(dot(N,H),0.0,1.0);
    float vh = clamp(dot(V,H),0.0,1.0);
    float f = 0.0204+0.9796*pow(1.0-vh,5.0);
    float a2 = alpha*alpha;
    float den = (a2-1.0)*nh*nh+1.0;
    float D = a2 / (3.141593*den*den);
    float masking = nl*sqrt(a2+(1.0-a2)*nv*nv) + nv*sqrt(a2+(1.0-a2)*nl*nl);
    float radiance = 0.21*f*D*nl / max(0.001,2.0*masking);
    return radiance/(1.0+0.34*radiance);
}

// Film at the boundary between air cells. Fade subpixel bubbles to their
// mean coverage. White water is a mixture of films, entrained air and holes.
float films(vec2 q,float footprint) {
    if (footprint > 1.0) return 0.38;
    vec2 cell = floor(q), f = fract(q);
    vec2 best = vec2(9.0);
    for (int j=-1;j<=1;++j) for (int i=-1;i<=1;++i) {
        vec2 d = vec2(i,j);
        vec2 jitter=vec2(hash(cell+d),hash(cell+d+37.7));
        vec2 v = d+0.13+0.74*jitter-f;
        float r=dot(v,v);
        best=vec2(min(best.x,r),min(best.y,max(best.x,r)));
    }
    float edge = sqrt(best.y)-sqrt(best.x);
    float film=1.0-smoothstep(0.0,0.19+footprint*0.22,edge);
    film*=smoothstep(0.06,0.44,best.x+0.19*hash(cell));
    return mix(film,0.38,smoothstep(0.26,1.0,footprint));
}

vec3 marshPlant(vec2 q, float seed, bool reed) {
    float variation=fract(seed*121.73);
    vec3 base=mix(vec3(0.19,0.31,0.105),vec3(0.39,0.51,0.16),variation);
    if (reed) {
        float y=q.y*0.5+0.5;
        float lateral=q.x+0.46*y*y*(0.72+0.28*sin(seed*15.0));
        float blade=floor(6.0*(lateral+1.0));
        float r=hash(vec2(blade,seed));
        float t=y/(0.48+0.52*r);
        float across=fract(6.0*(lateral+1.0))-0.5 + (r-0.5)*0.63*t*t;
        if (t>1.0 || abs(across)>0.21*(1.0-t*t)+0.01) discard;
        return mix(vec3(0.105,0.155,0.07),base*1.45,t)*(0.8+0.25*r+0.14*sign(across));
    }
    float r=length(q);
    float a=atan(q.y,q.x);
    if (seed>=1.0) {
        float layer=floor(seed);
        float petal=cos(8.0*a+6.283*fract(seed)+layer*2.8);
        if (r>0.58+0.37*petal) discard;
        vec3 ivory=mix(vec3(0.72,0.49,0.46),vec3(1.0,0.97,0.90),0.5+0.5*r);
        float fold=0.80+0.12*petal+0.08*sin(4.0*a);
        return mix(vec3(0.95,0.61,0.11),ivory*fold,smoothstep(0.18,0.4,r));
    }
    float edge=0.93+0.023*sin(a*13.0+seed*3.0)+0.012*cos(a*31.0);
    if (r>edge || (q.x>0.0 && abs(q.y)<0.135*q.x)) discard;
    float veins=1.0-smoothstep(0.0,0.042,abs(sin(a*6.0+0.24*sin(9.0*r)))*r);
    float speckle=ripple(q*16.0+seed,256.0).x;
    base*=0.91+0.14*speckle+0.09*cos(2.0*a)+0.15*r;
    base+=vec3(0.12,0.12,0.035)*veins*(1.0-r);
    return mix(base,vec3(0.48,0.43,0.15),0.48*smoothstep(edge-0.06,edge,r));
}

void main() {
    vec3 V = normalize(-fromCamera);
    float dist = length(fromCamera);
    vec3 rel = fromCamera - Offset.xyz;
    vec2 p = worldPhase(rel);
    vec3 normal = normalize(facing);
    float time = Offset.w;
    float sky = waterTint.a * Sky.a;
    vec3 light = sample_lightmap(Sampler2, ivec2(vec2(current.w, waterTint.a) * 240.0 + 0.5)).rgb;
    float fog = max(smoothstep(Ranges.x,Ranges.y,dist),smoothstep(Ranges.z,Ranges.w,max(abs(fromCamera.y),length(fromCamera.xz))));
    if (current.z>6.5) {
        vec3 leaf;
        if (current.z>8.5) {
            // Several fronds per floating raft. Use a seed-relative frame so
            // the small leaves travel and turn with the simulated centre.
            vec2 q=disc+current.x*57.0;
            vec3 cluster=ripple(3.0*q,256.0);
            float edge=length(disc*vec2(0.92,1.17))+0.79*(cluster.x-0.5);
            vec2 cell=q*(21.0+6.0*current.x)+0.91*cluster.yz;
            float carpet=ripple(q*6.0+cluster.yz*0.36,512.0).x;
            float coverage=1.0-smoothstep(0.51,0.99,edge+0.32*(carpet-0.5));
            // Search the closest four jittered centres. Leaves can straddle
            // cell edges, so a moving raft has neither clipped tips nor rows.
            if (edge>1.0) discard;
            vec2 base=floor(cell-0.5);
            float best=1.0, s=0.0;
            for (int j=0; j<2; ++j) for (int i=0; i<2; ++i) {
                vec2 id=base+vec2(i,j);
                float hue=hash(id+41.23);
                vec2 jitter=vec2(hash(id),hash(id+37.8))-0.5;
                vec2 local=cell-id-0.5-0.84*jitter;
                local.y+=0.7*local.x*jitter.x;
                local.y*=1.24;
                float r=0.26+0.28*hue+0.32*coverage;
                float d=dot(local,local)/(r*r);
                if (d<best) { best=d; s=hue; }
            }
            if (edge>0.65+0.32*s || (best>=1.0 && coverage<0.7)) discard;
            float pigment=0.25*s+0.42*cluster.x+0.33*carpet;
            leaf=mix(vec3(0.20,0.34,0.105),vec3(0.78,0.85,0.46),pigment);
            leaf*=1.08-0.19*best;
        } else leaf=marshPlant(disc,current.y,current.z>7.5);
        leaf*=exp(-habitat.w*vec3(3.2,1.8,1.4));
        fragColor=vec4(mix(leaf*light,Mist.rgb,fog),1.0);
        return;
    }
    float sediment = habitat.x;
    float warm = smoothstep(0.54, 1.0, habitat.y);
    float cold = 1.0 - smoothstep(0.02, 0.48, habitat.y);
    float sea = habitat.z;
    float foam = 0.0;
    float crestLight = 0.0;
    float shoreEnergy = 0.0;
    float footprint=max(length(dFdx(fromCamera)),length(dFdy(fromCamera)));
    float motion = min(1.0,length(current.xy));
    bool drop = current.z < -0.5;
    bool side = current.z > 1.5;
    float fine = 1.0 - smoothstep(8.0, 38.0, dist);
    if (drop) {
        float r2 = dot(disc, disc);
        if (r2 > 1.0) discard;
        normal = transpose(mat3(WaterView)) * vec3(disc, sqrt(1.0 - r2));
        foam = 0.23 + 0.4 * r2;
    } else if (current.z > 5.5) {
        // A short two-phase backtrace follows the actual FLIP velocities
        // on a curved jet. Cross-fade at resets to limit texture stretching.
        vec3 flow=vec3(current.x,disc.y,current.y);
        float y=rel.y+float(EyeBlock.y);
        vec2 plane=vec2(p.x+p.y+0.36*y, y+p.y-p.x);
        vec2 adv=vec2(flow.x+flow.z+0.36*flow.y, flow.y+flow.z-flow.x);
        float phase=fract(time*3.0);
        vec2 a=plane-adv*((phase-0.5)/3.0);
        vec2 b=plane-adv*((fract(phase+0.5)-0.5)/3.0);
        float mixFlow=abs(2.0*phase-1.0);
        vec3 n=mix(ripple(a*3.0,3072.0),ripple(b*3.0,3072.0),mixFlow);
        vec3 mist=mix(ripple(13.0*a+0.49*n.yz,13312.0),ripple(13.0*b+0.49*n.yz,13312.0),mixFlow);
        float energy=smoothstep(0.7,9.0,length(flow));
        float resolved=1.0-smoothstep(0.025,0.095,footprint);
        vec3 fold=vec3(n.y-n.z,0.36*n.y+n.z,n.y+n.z);
        normal=normalize(normal+fold*(0.028+0.071*energy)+
                 vec3(mist.z,mist.y,mist.y-mist.z)*resolved*(0.026+0.055*energy));
        // Along a fast free surface small air pockets stretch into
        // filaments. Sample both ends of a short streamline segment.
        float trail=ripple((plane-0.045*adv)*3.0,3072.0).x;
        float bubbles=habitat.w*(0.18+1.55*n.x+0.96*trail+0.7*mist.x);
        float film=films(plane*23.0+0.6*n.yz+0.44*mist.yz,footprint*23.0);
        foam=smoothstep(0.065,0.47,bubbles)*(0.29+0.36*film+0.34*mist.x);
    } else if (side && habitat.w <= 0.0) {
        // A wall of a resting pool is a stationary optical interface. Only
        // close to the moving contact line do we see capillary distortion.
        float rim = smoothstep(0.72, 0.94, disc.y) * fine;
        vec3 meniscus = ripple(vec2(p.x+p.y, time*0.28)*3.0, 3072.0);
        normal = normalize(normal + vec3(0, rim*(0.08+0.035*meniscus.y), 0));
    } else if (side) {
        // A feature at a fixed travel time accelerates down a fall as v = sqrt(2gh).
        float travel = sqrt(0.2 * (habitat.w + 0.15));
        float jet = smoothstep(0.0, 1.5, habitat.w);
        vec2 q = vec2(p.x + p.y, 4.2 * (time - travel));
        vec3 sheet = ripple(q * vec2(5.0, 0.92), 5120.0);
        vec3 streaks = ripple(q * vec2(21.0, 1.86) + 0.63 * sheet.yz, 21504.0);
        vec3 across = vec3(normal.z, 0, -normal.x);
        normal = normalize(normal + across * (sheet.y * 0.22 + streaks.y * 0.12) + vec3(0, sheet.z * 0.12, 0));
        foam = fine * (0.12 + 0.88 * jet) * smoothstep(0.38, 0.82, 0.62 * sheet.x + 0.38 * streaks.x);
    } else if (current.z < 0.5) {
        vec3 wind = swell(p, habitat.xyz);
        vec2 slope = sky * wind.yz;
        crestLight = sea * smoothstep(0.045,0.26,wind.x);
        if (disc.x>0.5) crestLight = max(crestLight,smoothstep(0.8,5.5,disc.y));
        vec2 uv = (rel.xz - Grid.xz) / float(EyeBlock.w);
        float effect = gridBlend(rel, uv);
        if (effect > 0.0) {
            vec2 ds = vec2(1.0 / float(textureSize(WaterWaves, 0).x), 0);
            vec4 field = texture(WaterWaves, uv);
            // Match the derivative of the bounded displacement on a world
            // wave. Its main slope already comes from the flood surface.
            float scale = 1.0;
            if (disc.x>0.5) {
                float t = tanh(heightOf(field));
                scale = 0.15*(1.0-t*t);
            }
            slope += effect * scale * (Grid.w > 1.5 ? 4.0 : 2.0) * vec2(
                heightOf(texture(WaterWaves, uv + ds.xy)) - heightOf(texture(WaterWaves, uv - ds.xy)),
                heightOf(texture(WaterWaves, uv + ds.yx)) - heightOf(texture(WaterWaves, uv - ds.yx)));
            foam = effect * field.b;
        }
        if (fine > 0.0) {
            // Short advection cycles keep neighbouring currents from pulling the pattern apart.
            float steepness = min(1.0, length(facing.xz) * 2.4);
            float phase = fract(time * (0.48 + 0.65 * steepness));
            vec2 q = p * 3.0 + vec2(-0.56, 0.32) * time;
            vec3 cap = ripple(q - current.xy * (phase - 0.5) * 6.0, 3072.0);
            if (motion > 0.01) {
                vec3 next = ripple(q - current.xy * (fract(phase + 0.5) - 0.5) * 6.0, 3072.0);
                cap = mix(cap, next, abs(2.0 * phase - 1.0));
            }
            vec3 detail = ripple(p * 11.0 + vec2(0.71, -1.2) * time, 11264.0);
            float roughness = (0.25 + 0.75 * sky + 0.8*Weather.x*sky*sea) * (1.0 - 0.65 * sediment) + 0.4 * sea;
            float resolved = 1.0-smoothstep(0.018,0.085,footprint);
            slope += fine * max(roughness, motion) * (0.052 * cap.yz + 0.032 * detail.yz * resolved);
            // Whitecaps occur on steep crests. A fast current or the foot of a fall entrains air.
            if (disc.x>0.5) {
                // Cross chop breaks up the reflected sky on a steep face.
                slope += fine*steepness*(0.079*cap.yz+0.048*detail.yz*resolved);
            }
            float crest = smoothstep(0.14+0.20*Weather.x,0.27+0.55*Weather.x,wind.x)*sea*sky;
            shoreEnergy = fine*sky*max(sea*(0.39+0.45*cap.x+0.30*crest),min(1.0,motion+foam));
            float aeration = motion*(0.10+0.60*steepness)+0.28*sqrt(habitat.w);
            // Film coverage increases quickly in an aerated wake. A weak
            // residual cloud breaks into islands before it vanishes.
            float froth = min(1.0,1.16*pow(max(foam,0.0),0.65)+fine*(0.82*crest+aeration));
            // On a steep face use world height as the third noise coordinate.
            // Avoid the binary grid mask, integer column levels and slope-
            // dependent UV shifts, all of which leave parallel white lines.
            vec2 tide = p+vec2(-0.15,0.08)*time+0.07*cap.yz;
            if (disc.x>0.5) {
                float y=rel.y+float(EyeBlock.y);
                vec2 flow=normal.xz;
                vec2 sheet=p+vec2(0.53,-0.79)*(y+1.5*time);
                vec3 pocket=ripple(sheet*0.56+0.24*cap.yz,573.44);
                float churn=smoothstep(0.03,0.55,length(flow));
                float crestZone=smoothstep(0.35,4.0,disc.y+1.55*(pocket.x-0.5));
                float waveEnergy=0.36*churn+0.27*crestZone;
                froth=fine*clamp(waveEnergy*(0.52+0.87*pocket.x)+0.13*crest+0.08*foam,0.0,0.86);
                tide+=vec2(0.53,-0.79)*y+0.31*pocket.yz;
                shoreEnergy*=0.35;
            }
            foam=0.0;
            if (froth>0.025) {
                float air=ripple(tide*1.6+0.28*cap.yz,1638.4).x;
                vec2 drift = 0.11*cap.yz+0.036*detail.yz;
                vec3 patchNoise=ripple(tide*3.7+drift+0.20*cap.yz,3788.8);
                float voids=ripple(tide*12.0+0.54*patchNoise.yz,12288.0).x;
                float cover=smoothstep(0.39,0.85,froth+0.63*(air-0.5)+0.53*(patchNoise.x-0.5)+0.31*(voids-0.5));
                float lace=films(tide*16.0+1.4*drift+0.48*patchNoise.yz,16.0*footprint);
                float fineAir=ripple(tide*49.0+0.9*patchNoise.yz,50176.0).x;
                float torn = smoothstep(0.20,0.59,voids+0.29*fineAir+0.32*(froth-0.68));
                float skin = mix(0.16+0.51*lace,0.67+0.20*fineAir+0.13*lace,torn);
                foam=clamp(cover*skin+lace*froth*(1.0-cover)*0.14*smoothstep(0.12,0.61,cover),0.0,0.98);
                normal+=vec3(detail.y,0,detail.z)*foam*0.16;
            }
        }
        normal = normalize(normal - vec3(slope.x, 0, slope.y));
    }
    if (dot(normal, V) < 0.0) normal = -normal;
    float nv = clamp(dot(normal, V), 0.0, 1.0);
    float fresnel = 0.0204 + 0.9796 * pow(1.0 - nv, 5.0);
    if (Mist.w > 0.5) fresnel = mix(1.0, fresnel, smoothstep(0.63, 0.69, nv));
    vec3 mirror = reflect(-V, normal);
    vec3 L = vec3(Sun.xy,0.0);
    float grazing = 1.0-smoothstep(0.0,0.50,mirror.y);
    float lowSun = (1.0-smoothstep(0.04,0.53,Sun.y))*smoothstep(0.11,0.42,Sun.z);
    vec3 source = mix(vec3(1.0,0.96,0.87),vec3(1.0,0.49,0.19),lowSun);
    float glint = max(0.0,dot(mirror,L));
    float rough = 0.028+0.012*sea+0.042*min(1.0,motion)+0.085*foam
            + 0.044*smoothstep(0.025,0.24,footprint);
    vec3 env = mix(Sky.rgb*0.89,Mist.rgb,grazing);
    env += source*Sun.z*(0.09+0.20*lowSun)*pow(glint,14.0);
    float visibility = sky * (1.0-Mist.w);
    // Bulk scattering colour and spectral extinction per block. Suspended matter absorbs
    // blue light first in marshes. Clear seawater loses red first, exposing turquoise shallows.
    vec3 tint = mix(vec3(0.056, 0.19, 0.21), vec3(0.016, 0.114, 0.19), sea);
    tint = mix(tint, vec3(0.024, 0.26, 0.30), warm);
    tint = mix(tint, vec3(0.042, 0.165, 0.24), cold);
    vec3 tannin = mix(vec3(0.205, 0.249, 0.119), vec3(0.105, 0.25, 0.177), warm);
    tint = mix(tint, tannin, smoothstep(0.20, 0.95, sediment));
    vec3 scatter = (tint * 0.94 + waterTint.rgb * 0.06) * light;
    scatter *= scatter;
    vec3 reflection = mix(scatter, env * env, sky * (1.0 - Mist.w));
    if (Mist.w > 0.5) {
        reflection = mix(Mist.rgb * Mist.rgb, scatter, 0.45 + 0.4 * mirror.y);
    }
    vec3 body = scatter;
    float alpha = 1.0;
#ifdef WATER_FAST
    alpha = clamp(0.49 + 0.47 * sediment + 0.5 * fresnel + 0.4 * foam + 0.08 * motion - 0.13 * warm, 0.0, 1.0);
    body *= mix(vec3(0.78, 1.45, 1.9), vec3(1), sediment);
#else
    mat4 inv = inverse(ProjMat);
    vec2 uv = gl_FragCoord.xy / vec2(textureSize(SceneSampler, 0));
    vec3 point = mat3(WaterView) * fromCamera;
    float gap = max(0.0, sceneZ(inv, uv) + point.z);
    float lengthInWater = min(30.0, gap * dist / max(-point.z, 0.05));
    if (current.z<=5.5 && side && habitat.w>0.0) lengthInWater=min(lengthInWater,1.35);
    if (Mist.w > 0.5) lengthInWater = 0.12;
    if (drop) lengthInWater = 0.075;
    vec3 ray = refract(-V, normal, Mist.w > 0.5 ? 1.333 : 0.7502);
    vec3 travel=ray*min(lengthInWater,drop ? 0.038 : 1.2);
    float maxOffset=0.035;
    if (current.z>5.5 && Mist.w<0.5) {
        // Approximate the second water/air interface by the local
        // cross-section normal to the FLIP flow. The far wall is in air.
        vec3 flow=vec3(current.x,disc.y,current.y);
        float speed=length(flow);
        vec3 axis=flow/max(0.001,speed);
        vec3 section=normal-axis*dot(normal,axis);
        vec3 across=ray-axis*dot(ray,axis);
        float radius=mix(0.43,0.29,smoothstep(3.0,15.0,speed));
        vec3 entry=section*(radius/max(length(section),0.001));
        float chord=clamp(-2.0*dot(entry,across)/max(dot(across,across),0.001),0.02,1.3);
        vec3 exitPoint=entry+chord*across;
        vec3 outside=refract(ray,-exitPoint/max(length(exitPoint),0.001),1.333);
        float weight=smoothstep(2.0,6.0,speed)*smoothstep(0.18,0.75,length(section))
                    *smoothstep(0.0,0.9,dot(outside,outside));
        vec3 airRay=ray*min(lengthInWater,chord)+outside*clamp(lengthInWater-chord,0.0,3.8);
        float thickness=min(lengthInWater,mix(radius*(0.4+1.6*nv),chord,weight));
        travel=mix(ray*thickness,airRay,weight);
        lengthInWater=thickness;
        maxOffset=0.10;
    }
    // Reject displaced lookups on foreground geometry.
    vec2 shifted=projectUV(point+mat3(WaterView)*travel);
    vec2 offset=shifted-uv;
    shifted=uv+offset*min(1.0,maxOffset/max(1e-5,length(offset)));
    vec3 receiver = scenePoint(inv, shifted);
    float behind = point.z - receiver.z;
    float valid = border(shifted) * smoothstep(0.01, 0.15, behind);
    vec2 through = mix(uv, shifted, valid);
    vec3 background = texture(SceneSampler, through).rgb;
    vec3 extinction = mix(vec3(0.51, 0.212, 0.184), vec3(0.42, 0.127, 0.076), sea);
    extinction = mix(extinction, vec3(0.315, 0.106, 0.088), warm);
    extinction = mix(extinction, vec3(0.44, 0.196, 0.109), cold);
    extinction += sediment * sediment * vec3(0.81, 0.94, 1.88);
    if (sediment > 0.33 && fine > 0.0) {
        float silt = ripple(p * 0.64 + vec2(-0.027, 0.015) * time, 655.36).x - 0.5;
        extinction *= 1.0 + silt * 0.56 * fine * sediment;
        scatter *= 1.0 + silt * 0.62 * fine * sediment;
    }
    if (current.z==0.0 && disc.x>0.5) {
        float air = smoothstep(1.0,5.0,disc.y);
        extinction+=air*vec3(0.32,0.19,0.15);
        scatter+=air*vec3(0.026,0.075,0.082)*light*light;
    }
    // Only actual intersections of moving water with the scene can
    // gather a thin rim of foam. Break it into islands along the bank.
    if (shoreEnergy>0.1 && lengthInWater<1.10 && Mist.w<0.5) {
        vec3 swash = ripple(p*2.75+vec2(0.26,-0.35)*time,2816.0);
        float edge = 1.0-smoothstep(0.015,0.21+0.88*swash.x,lengthInWater);
        vec2 q = p*19.0+0.81*swash.yz-current.xy*0.65;
        float teeth = ripple(q+0.45*time,19456.0).x;
        float skirt = smoothstep(0.49,1.10,edge*shoreEnergy*1.28+0.48*teeth);
        foam=max(foam, skirt*(0.55+0.36*films(q,19.0*footprint)));
    }
    vec3 transmission = exp(-extinction * lengthInWater);
    vec3 transmitted = background * background;
    if (!drop && !side && Mist.w < 0.5 && lengthInWater < 10.0 && fine > 0.0 && sky > 0.1) {
        vec3 floorPoint = transpose(mat3(WaterView)) * (receiver - point);
        vec2 bottom = p + floorPoint.xz;
        bottom.x -= Sun.x * floorPoint.y * 0.52;
        float focus = Sun.z * sky * fine * valid * (1.0 - sediment) * (1.0 + 0.6 * warm) * smoothstep(0.0, 0.6, -floorPoint.y)
                * (1.0 - smoothstep(4.0, 10.0, lengthInWater));
        transmitted *= 1.0 + focus * caustics(bottom, time);
    }
    body = mix(scatter, transmitted, transmission);
    if (fresnel > 0.045 && dist < 48.0 && !drop) {
        vec4 hit = reflected(inv,point,mat3(WaterView)*mirror,rough);
        float weight = hit.a*smoothstep(0.045,0.11,fresnel)*(1.0-smoothstep(30.0,48.0,dist));
        reflection = mix(reflection,hit.rgb,weight);
        visibility *= 1.0-weight;
    }
#endif
    float sun = Sun.z * visibility;
    vec3 spec = source * sun * (sunDisc(normal,V,L,nv,rough)+0.042*pow(glint,78.0));
    // Forward scattering through the thin upper part of a breaking crest.
    float back = max(0.0,dot(-V,L));
    body += source * vec3(0.053,0.31,0.26) * sun * crestLight
          * (0.12+0.88*pow(back,4.0)) * (1.0-0.7*sediment);
    if (current.z > 5.5) {
        // Multiple scattering in submerged bubbles desaturates the
        // turbulent rim. Keep the unbroken core optically clear.
        float opticalDepth=habitat.w*(0.60+0.74*nv)+foam*0.35;
        vec3 ambient=light*light;
        body=mix(body,ambient*vec3(0.46,0.66,0.77),1.0-exp(-opticalDepth));
        // Diffuse room light reflected at grazing angles. Two interfaces
        // brighten the rim of a free jet even with no visible sky.
        reflection+=ambient*vec3(0.24,0.34,0.41)*(1.0-sky)*smoothstep(0.24,0.94,1.0-nv);
        fresnel=1.0-(1.0-fresnel)*(1.0-fresnel);
        spec+=light*light*vec3(0.72,0.86,1.0)*pow(max(0.0,mirror.y),14.0)*0.66;
        alpha=max(alpha,foam);

    }
    vec3 colour = mix(body, reflection, fresnel) + spec;
    vec3 frothLight = vec3(0.76,0.92,1.08)*(0.88+0.12*max(0.0,normal.y))
                       +source*sun*(0.095+0.17*max(0.0,dot(L,normal)));
    // Bubbles also receive indirect light from the water below.
    vec3 fill=vec3(0.62,0.86,1.0)*max(light.g,light.r);
    vec3 diffuse=mix(light,fill,0.28);
    colour = mix(colour,diffuse*diffuse*frothLight*1.22,foam);
    fragColor = vec4(mix(sqrt(max(colour, vec3(0))), Mist.rgb, fog), alpha);
}
