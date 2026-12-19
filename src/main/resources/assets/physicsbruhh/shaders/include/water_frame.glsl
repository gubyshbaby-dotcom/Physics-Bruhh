#ifndef PHYSICSBRUHH_WATER_GLSL
#define PHYSICSBRUHH_WATER_GLSL

layout(std140) uniform WaterFrame {
    mat4 WaterView;
    ivec4 EyeBlock;  // camera block, grid width in blocks
    vec4 Offset;     // camera block minus camera, simulation time in seconds
    vec4 Grid;       // grid origin relative to EyeBlock, tick fraction (-1 asleep)
    vec4 Sun;        // direction in XY, intensity, zero-to-one clip space
    vec4 Sky;        // sky colour, open dimension
    vec4 Mist;       // fog colour, camera underwater
    vec4 Ranges;     // environmental and distance fog
    vec4 Weather;    // storm energy, synchronised game time, active world surge
};

uniform sampler2D WaterWaves;

// Wrap only the origin. Integer frequencies in a 1024-block tile keep the phases continuous.
vec2 worldPhase(vec3 relative) {
    return vec2(EyeBlock.xz & 1023) + relative.xz;
}

// Four deep-water gravity waves with different fetch and direction. The second harmonic
// narrows the crests. Return elevation and its analytic X/Z derivatives together.
vec3 swell(vec2 p, vec3 water) {
    const vec4 kx = vec4(110, 53, 256, -187) * (6.2831853 / 1024.0);
    const vec4 kz = vec4(41, 169, 105, 430) * (6.2831853 / 1024.0);
    vec4 phase = kx * p.x + kz * p.y - Weather.y * vec4(2775,3411,4214,5539) * (6.2831853/6553.6);
    vec4 a = mix(vec4(0.012, 0.008, 0.019, 0.008), vec4(0.113, 0.066, 0.046, 0.025), water.z);
    a *= 1.0 - 0.84 * water.x;
    vec4 s = sin(phase);
    vec4 grad = a * cos(phase) * (1.0 + 0.62 * s);
    vec3 swellField = vec3(dot(a, s + 0.31 * (s * s - 0.5)), dot(kx, grad), dot(kz, grad));
    // Short, crossing wind seas. Keep height and shading in phase, including
    // at a 1024-block wrap. Dispersion follows omega = sqrt(g * |k|).
    const vec3 sx = vec3(584, 814, 375) * (6.2831853 / 1024.0);
    const vec3 sz = vec3(268, -332, 1085) * (6.2831853 / 1024.0);
    vec3 chop = sx*p.x + sz*p.y - Weather.y*vec3(6488,7583,8668)*(6.2831853/6553.6);
    vec3 b = vec3(0.012,0.008,0.005) * (0.32+0.68*water.z) * (1.0-0.77*water.x);
    vec3 dg = b*cos(chop);
    swellField += vec3(dot(b,sin(chop)),dot(sx,dg),dot(sz,dg));
    // Match the native hull sampler. Weather grows long waves gradually,
    // leaving the short-wave phase continuous as the rain clears.
    if (Weather.x>0.0) {
        const vec3 wx=vec3(56,85,-38)*(6.2831853/1024.0);
        const vec3 wz=vec3(19,-57,141)*(6.2831853/1024.0);
        vec3 phaseLong=wx*p.x+wz*p.y-Weather.y*vec3(1969,2586,3091)*(6.2831853/6553.6);
        vec3 amp=vec3(0.61,0.31,0.18)*Weather.x*(0.14+0.86*water.z)*(1.0-0.85*water.x);
        vec3 slopeLong=amp*cos(phaseLong);
        swellField+=vec3(dot(amp,sin(phaseLong)),dot(wx,slopeLong),dot(wz,slopeLong));
    }
    return swellField;
}

float heightOf(vec4 sampleValue) {
    if (Grid.w > 1.5) return sampleValue.r;
    return (mix(sampleValue.r, sampleValue.g, Grid.w) * 255.0 - 128.0) / 512.0;
}

float gridBlend(vec3 relative, vec2 uv) {
    if (Grid.w < 0.0 || any(greaterThan(abs(uv - 0.5), vec2(0.5)))) return 0.0;
    float level = texture(WaterWaves, uv).a * 255.0;
    float different = abs(relative.y - Grid.y - (level - 128.0) * 0.25);
    if (Grid.w > 1.5) different = min(different, abs(relative.y - Grid.y - texture(WaterWaves, uv).r - (level - 128.0) * 0.25));
    vec2 edge = abs(uv - 0.5);
    return (1.0 - smoothstep(0.38, 0.50, max(edge.x, edge.y))) * (1.0 - smoothstep(0.35, 0.65, different));
}

#endif
