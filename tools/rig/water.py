"""Numerical smoke test for the actual water compute shader on a headless EGL device.

Requires Python 3, numpy and moderngl. Run python tools/rig/water.py from the repository root.
"""
from pathlib import Path
import moderngl as gl
import numpy as np


source = Path("src/main/resources/assets/physicsbruhh/shaders/core/water.comp").read_text()
ctx = gl.create_standalone_context(backend="egl")
print(ctx.info["GL_RENDERER"])
inject, solve, display = [
    ctx.compute_shader("#version 430 core\n" + define + "\n" + source)
    for define in ("#define INJECT", "", "#define DISPLAY")
]


def simulate(depth, vortex):
    # Resting water, and a dry strip separating the last three columns.
    bed = np.zeros((32, 32, 4), dtype="u1")
    bed[:, :] = [int(depth * 40), 128, 128, 128]
    bed[:, 28] = 0
    terrain = ctx.texture((32, 32), 4, bed.tobytes())
    terrain.filter = (gl.NEAREST, gl.NEAREST)
    terrain.use(2)
    zero = np.zeros((256, 256, 4), dtype="f2")
    fields = [ctx.texture((256, 256), 4, zero.tobytes(), dtype="f2") for _ in range(2)]
    for field in fields:
        field.repeat_x = field.repeat_y = False
    params = np.zeros(448, dtype="f4")
    params[4:6] = [0.125, 0.05 / 8]
    params[264:272] = [16, 16, 5, 2.7, 0, 0, 0, 0] if vortex else [10, 16, 6, 0.7, 1, 0, 1, 0]
    uniform = ctx.buffer(params)
    uniform.bind_to_uniform_block(0)

    def advance(shader):
        fields[0].use(1)
        fields[1].bind_to_image(3, read=False, write=True)
        shader.run(32, 32, 1)
        ctx.memory_barrier()
        fields.reverse()

    for tick in range(20):
        params[3] = int(tick == 0 or vortex)
        params[6] = tick
        uniform.write(params)
        advance(inject)
        for _ in range(8):
            advance(solve)

    def read():
        return np.frombuffer(fields[0].read(), np.float16).reshape(256, 256, 4).astype("f")

    state = read()
    assert np.isfinite(state).all()
    assert abs(state[:, 232:]).max() < 0.001, "disturbance crossed a dry strip"
    if vortex:
        assert state[128, 128, 0] < -0.5
        speed = np.linalg.norm(state[:, :, 1:3], axis=2).max()
        assert 1.5 < speed < 4
        print("Vortex core", state[128, 128, 0], "peak speed", speed)
    else:
        pos = (state[128, :, 0].argmax() + 0.5) / 8
        expected = np.sqrt(9.81 * depth)
        print("Depth", depth, "speed", pos - 10, "expected", expected)
        assert abs(pos - 10 - expected) < 0.5
    advance(display)
    assert np.allclose(read()[:, :, 0], state[:, :, 0])
    if not vortex and depth == 1:
        # Repeated whitewater doses against a dry bank, then turn the jet off.
        for field in fields:
            field.write(zero.tobytes())
        amounts = []
        params[8:12] = [27.7,16,-1.0,0.37]
        params[3] = 0
        for tick in range(34):
            params[2] = int(tick < 10)
            uniform.write(params)
            advance(inject)
            for _ in range(8):
                advance(solve)
            if tick in (0,9,33):
                bubbles=read()
                assert np.isfinite(bubbles).all() and abs(bubbles[:,:,:3]).max()<0.001
                assert not bubbles[:,232:,3].any(), "foam crossed the wall"
                amounts.append(bubbles[:,:,3].sum())
        assert 0 < amounts[0] < amounts[1] and 0 < amounts[2] < amounts[1]
        print("Foam before, during and after sustained impact", *amounts)
    for resource in [terrain, uniform, *fields]:
        resource.release()


simulate(1, False)
simulate(4, False)
simulate(4, True)
