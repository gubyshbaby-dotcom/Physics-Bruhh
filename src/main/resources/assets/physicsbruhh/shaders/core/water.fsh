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
    return 0.68 * exp(-line * 20.0) + 0.35 * exp(-abs(m.x - 0.46) * 28.0) - 0.12;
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
vec3 reflected(mat4 inv, vec3 point, vec3 dir, vec3 environment) {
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
            vec3 colour = texture(SceneSampler, uv).rgb;
            return mix(environment, colour * colour, confidence * 0.93);
        }
        stepSize *= 1.62;
        t += stepSize;
    }
    return environment;
}
#endif

void main() {
    vec3 V = normalize(-fromCamera);
    float dist = length(fromCamera);
    vec3 rel = fromCamera - Offset.xyz;
    vec2 p = worldPhase(rel);
    vec3 normal = normalize(facing);
    float time = Offset.w;
    float sky = waterTint.a * Sky.a;
    vec3 light = sample_lightmap(Sampler2, ivec2(vec2(current.w, waterTint.a) * 240.0 + 0.5)).rgb;
    float sediment = habitat.x;
    float warm = smoothstep(0.54, 1.0, habitat.y);
    float cold = 1.0 - smoothstep(0.02, 0.48, habitat.y);
    float sea = habitat.z;
    float foam = 0.0;
    float motion = length(current.xy);
    bool drop = current.z < -0.5;
    bool side = current.z > 1.5;
    float fine = 1.0 - smoothstep(8.0, 38.0, dist);
    if (drop) {
        float r2 = dot(disc, disc);
        if (r2 > 1.0) discard;
        normal = transpose(mat3(WaterView)) * vec3(disc, sqrt(1.0 - r2));
        foam = 0.23 + 0.4 * r2;
    } else if (current.z > 5.5) {
        float trail = rel.y + float(EyeBlock.y) + time * 5.2;
        vec2 q = vec2(p.x + p.y, p.x - p.y + trail * 0.38);
        vec3 n = ripple(q * vec2(7.0, 3.0), 1024.0);
        vec3 mist = ripple(21.0 * q + 0.67 * n.yz, 1024.0);
        normal = normalize(normal + vec3(n.y, mist.y, n.z) * (0.145 + 0.16 * habitat.w));
        foam = 0.033 + 0.92 * smoothstep(0.46, 1.07, 0.56 * habitat.w + 0.45 * n.x + 0.29 * mist.x);
    } else if (side) {
        // A feature at a fixed travel time accelerates down a fall as v = sqrt(2gh).
        float travel = sqrt(0.2 * (habitat.w + 0.15));
        float jet = smoothstep(0.0, 1.5, habitat.w);
        vec2 q = vec2(p.x + p.y, habitat.w > 0.0 ? 4.2 * (time - travel) : rel.y + float(EyeBlock.y) + time);
        vec3 sheet = ripple(q * vec2(5.0, 0.92), 5120.0);
        vec3 streaks = ripple(q * vec2(21.0, 1.86) + 0.63 * sheet.yz, 21504.0);
        vec3 across = vec3(normal.z, 0, -normal.x);
        normal = normalize(normal + across * (sheet.y * 0.22 + streaks.y * 0.12) + vec3(0, sheet.z * 0.12, 0));
        foam = fine * (0.12 + 0.88 * jet) * smoothstep(0.38, 0.82, 0.62 * sheet.x + 0.38 * streaks.x);
    } else if (current.z < 0.5) {
        vec3 wind = swell(p, habitat.xyz);
        vec2 slope = sky * wind.yz;
        vec2 uv = (rel.xz - Grid.xz) / float(EyeBlock.w);
        float effect = gridBlend(rel, uv);
        if (effect > 0.0) {
            vec2 ds = vec2(1.0 / float(textureSize(WaterWaves, 0).x), 0);
            slope += effect * (Grid.w > 1.5 ? 4.0 : 2.0) * vec2(
                heightOf(texture(WaterWaves, uv + ds.xy)) - heightOf(texture(WaterWaves, uv - ds.xy)),
                heightOf(texture(WaterWaves, uv + ds.yx)) - heightOf(texture(WaterWaves, uv - ds.yx)));
            foam = effect * texture(WaterWaves, uv).b;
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
            float roughness = (0.25 + 0.75 * sky) * (1.0 - 0.65 * sediment) + 0.4 * sea;
            slope += fine * max(roughness, motion) * (0.062 * cap.yz + 0.032 * detail.yz);
            // Whitecaps occur on steep crests. A fast current or the foot of a fall entrains air.
            float crest = smoothstep(0.105, 0.205, wind.x) * sea * sky;
            float aeration = motion * (0.16 + 0.54 * steepness) + 0.28 * sqrt(habitat.w);
            float froth = foam * 0.89 + fine * (crest + aeration) * smoothstep(0.35, 0.83, cap.x);
            if (froth > 0.015) {
                vec2 flow = current.xy * (phase - 0.5);
                float bubbles = ripple(p * 27.0 + 1.7 * cap.yz - 9.0 * flow + vec2(time, 0), 27648.0).x;
                float pattern = 0.36 * cap.x + 0.36 * detail.x + 0.28 * bubbles;
                foam = mix(0.31 * froth, 0.92, smoothstep(0.61, 1.12, 0.72 * froth + pattern))
                        * smoothstep(0.015, 0.2, froth);
                normal += vec3(detail.y, 0, detail.z) * foam * 0.23;
            }
        }
        normal = normalize(normal - vec3(slope.x, 0, slope.y));
    }
    if (dot(normal, V) < 0.0) normal = -normal;
    float nv = clamp(dot(normal, V), 0.0, 1.0);
    float fresnel = 0.0204 + 0.9796 * pow(1.0 - nv, 5.0);
    if (Mist.w > 0.5) fresnel = mix(1.0, fresnel, smoothstep(0.63, 0.69, nv));
    vec3 mirror = reflect(-V, normal);
    vec3 env = mix(Mist.rgb, Sky.rgb, smoothstep(0.0, 0.48, mirror.y));
    // Bulk scattering colour and spectral extinction per block. Suspended matter absorbs
    // blue light first in marshes. Clear seawater loses red first, exposing turquoise shallows.
    vec3 tint = mix(vec3(0.075, 0.285, 0.285), vec3(0.018, 0.165, 0.286), sea);
    tint = mix(tint, vec3(0.018, 0.43, 0.52), warm);
    tint = mix(tint, vec3(0.042, 0.165, 0.24), cold);
    vec3 tannin = mix(vec3(0.205, 0.249, 0.119), vec3(0.105, 0.25, 0.177), warm);
    tint = mix(tint, tannin, smoothstep(0.20, 0.95, sediment));
    vec3 scatter = (tint * 0.86 + waterTint.rgb * 0.14) * light;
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
    if (side) lengthInWater = min(lengthInWater, current.z > 5.5 ? 0.58 : 1.35);
    if (Mist.w > 0.5) lengthInWater = 0.12;
    if (drop) lengthInWater = 0.075;
    // Snell's law. Keep the unbent sample if the displaced lookup crosses an object in front.
    vec3 ray = refract(-V, normal, Mist.w > 0.5 ? 1.333 : 0.7502);
    vec2 shifted = projectUV(point + mat3(WaterView) * ray * min(lengthInWater, drop ? 0.038 : 1.2));
    vec2 offset = shifted - uv;
    shifted = uv + offset * min(1.0, 0.035 / max(1e-5, length(offset)));
    vec3 receiver = scenePoint(inv, shifted);
    float behind = point.z - receiver.z;
    float valid = border(shifted) * smoothstep(0.01, 0.15, behind);
    vec2 through = mix(uv, shifted, valid);
    vec3 background = texture(SceneSampler, through).rgb;
    vec3 extinction = mix(vec3(0.51, 0.212, 0.184), vec3(0.42, 0.127, 0.076), sea);
    extinction = mix(extinction, vec3(0.36, 0.077, 0.063), warm);
    extinction = mix(extinction, vec3(0.44, 0.196, 0.109), cold);
    extinction += sediment * sediment * vec3(0.81, 0.94, 1.88);
    if (sediment > 0.33 && fine > 0.0) {
        float silt = ripple(p * 0.64 + vec2(-0.027, 0.015) * time, 655.36).x - 0.5;
        extinction *= 1.0 + silt * 0.56 * fine * sediment;
        scatter *= 1.0 + silt * 0.62 * fine * sediment;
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
        reflection = mix(reflection, reflected(inv, point, mat3(WaterView) * mirror, reflection),
                         smoothstep(0.045, 0.11, fresnel) * (1.0 - smoothstep(30.0, 48.0, dist)));
    }
#endif
    float glint = clamp(dot(mirror, vec3(Sun.xy, 0)), 0.0, 1.0);
    vec3 spec = vec3(1.0, 0.93, 0.79) * Sun.z * sky * (1.0 - Mist.w)
            * (0.16 * pow(glint, 48.0) + 2.7 * pow(glint, 900.0));
    if (current.z > 5.5) {
        // The background copy predates water. At grazing angles a jet reflects the sky
        // and entrained air scatters light, even when looking down toward the bed.
        body = mix(body, scatter * vec3(1.0, 1.65, 1.95), 0.36);
        fresnel = max(fresnel, sky * (0.087 + 0.12 * habitat.w));
    }
    vec3 colour = mix(body, reflection, fresnel) + spec;
    colour = mix(colour, light * light * vec3(0.78, 0.91, 0.96), foam);
    float fog = max(smoothstep(Ranges.x, Ranges.y, dist), smoothstep(Ranges.z, Ranges.w, max(abs(fromCamera.y), length(fromCamera.xz))));
    fragColor = vec4(mix(sqrt(max(colour, vec3(0))), Mist.rgb, fog), alpha);
}
