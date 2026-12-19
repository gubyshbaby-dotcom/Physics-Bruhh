"""Run the lake shader with and without an external impulse in a headless EGL context."""
from pathlib import Path
import moderngl as gl
import numpy as np


shaders = Path("src/main/resources/assets/physicsbruhh/shaders")
src = (shaders / "core/lava_waves.fsh").read_text().replace(
    "#include <physicsbruhh:lava_frame.glsl>", (shaders / "include/lava_frame.glsl").read_text()
)
ctx = gl.create_standalone_context(backend="egl")
print(ctx.info["GL_RENDERER"])
program = ctx.program(vertex_shader="""#version 330
#extension GL_ARB_separate_shader_objects : require
layout(location = 0) out vec2 texCoord;
void main() {
    vec2 p = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
    texCoord = p;
    gl_Position = vec4(2.0*p-1.0,0.0,1.0);
}""", fragment_shader=src)
vao = ctx.vertex_array(program, [])
states = [ctx.texture((256, 256), 4, dtype="f2") for _ in range(2)]
targets = [ctx.framebuffer([a]) for a in states]
terrain = np.zeros((64, 64, 4), dtype="u1")
terrain[1:63, 1:63, 0] = 64
bed = ctx.texture((64, 64), 4, terrain.tobytes())
bed.filter = gl.NEAREST, gl.NEAREST
bed.use(1)
program["InSampler"].value = 0
program["LavaWavesMap"].value = 1

params = np.zeros(32, dtype="f")
params[20:24] = [0.35, 1, 0, 1]
params[28:32] = [1/256, 4, 1/64, 1]
step = np.zeros(72, dtype="f")
step[4:12] = [1/30, 0, 0, 1, 128, 128, 6, 3]
frame = ctx.buffer(params)
tick = ctx.buffer(step)
program["LavaFrame"].binding = 0
program["LavaWavesStep"].binding = 1
frame.bind_to_uniform_block(0)
tick.bind_to_uniform_block(1)


def simulate(viscosity, cooling, impulse=True):
    params[23] = cooling
    params[31] = viscosity
    frame.write(params)
    for target in targets:
        target.clear()
    for i in range(120):
        step[7] = int(i == 0 and impulse)
        tick.write(step)
        states[i % 2].use(0)
        targets[1 - i % 2].use()
        vao.render(gl.TRIANGLES, vertices=3)
    raw = np.frombuffer(states[0].read(), np.float16).reshape(256, 256, 4).astype("f")
    assert np.isfinite(raw).all() and np.abs(raw[:4]).max() == 0
    assert raw[:, :, 3].min() >= 0 and raw[:, :, 3].max() <= 1
    motion = np.sum(raw[:, :, 1]**2)
    heat, crust = raw[128, 128, 2:]
    bank = raw[4, 4, 3]
    print("Viscosity", viscosity, "motion", motion, "heat", heat, "crust", crust, "bank", bank)
    return motion, heat, crust, bank


assert simulate(1, 1, impulse=False)[0] > 0.0001
hot = simulate(0.3, 0.2)
thick = simulate(3, 0.2)
cold = simulate(0.3, 3)
assert hot[0] > thick[0]
assert cold[1] < hot[1]
assert cold[3] > cold[2] > hot[2]
