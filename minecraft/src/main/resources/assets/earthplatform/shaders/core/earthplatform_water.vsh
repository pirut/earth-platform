#version 150

// Plain far water: dropped by the Earth's curve (see EarthView), rendered in 32-bit float depth when
// FarPlainDepth is active, with pre-curvature camera-relative coordinates for world-space tiling,
// wave normals, Fresnel, depth absorption, and Rayleigh/Mie aerial perspective.
in vec3 Position;
in vec4 Color;
in vec2 UV0;
in ivec2 UV2;
in vec3 Normal;

uniform sampler2D Sampler2;
uniform mat4 ModelViewMat;
uniform mat4 ProjMat;
uniform vec3 ChunkOffset;
uniform int FogShape;
uniform float EarthCurvature;
uniform float EarthFlat;
uniform float EarthDepthBias;
// How far a water top reaches past its edges, per block of distance (see FarWaterShader#grow).
uniform float EarthGrow;

out float vertexDistance;
out vec4 vertexColor;
out vec2 texCoord0;
out float height;
out vec3 earthFrom;
out vec3 earthNormal;
#ifdef EARTH_PATCH_MASK
uniform vec3 EarthPatchOrigin;
out vec3 earthPosition;
#endif

void main() {
    vec3 pos = Position + ChunkOffset;
    // Water merged to different lengths meets mid-edge, where rounding leaves pinholes that show the sea floor; each top
    // reaches a little past its edges. Its corners come as (west, north), (west, south), (east, south), (east, north).
    // Seen all but level, a block along the view has hardly any length on screen, so the reach is that much longer.
    if (Normal.y > 0.5) {
        int corner = gl_VertexID & 3;
        vec2 outward = vec2(corner >= 2 ? 1.0 : -1.0, corner == 1 || corner == 2 ? 1.0 : -1.0);
        float far = max(length(pos), 0.001);
        vec3 view = pos / far;
        vec2 reach = EarthGrow * far * sqrt(max(1.0 - view.zx * view.zx, 0.0)) / max(abs(view.y), 1.0 / 1024.0);
        // An edge lying exactly level or upright on screen, as at a yaw of 0 or 90 degrees, rounds alike in both
        // rectangles, and reaching over it would draw a whole row twice. The curve bends edges, so none stays level.
        if (EarthCurvature == 0.0) {
            mat4 clip = ProjMat * ModelViewMat;
            vec4 at = clip * vec4(pos, 1.0);
            vec2 alongX = clip[0].xy * at.w - at.xy * clip[0].w, alongZ = clip[2].xy * at.w - at.xy * clip[2].w;
            vec2 tilt = vec2(min(abs(alongZ.x), abs(alongZ.y)) / max(length(alongZ), 1e-12),
                    min(abs(alongX.x), abs(alongX.y)) / max(length(alongX), 1e-12));
            reach *= step(vec2(1e-6), tilt);
        }
        pos.xz += outward * reach;
    }
    height = pos.y;
    earthFrom = pos;
    earthNormal = Normal;
    float curveRadius = max(0.0, length(pos.xz) - EarthFlat);
    pos.y -= EarthCurvature * curveRadius * curveRadius;
    gl_Position = ProjMat * ModelViewMat * vec4(pos, 1.0);
    // EarthDepthBias steps of the [0, 1] depth range nearer (0 when rendered in 32-bit float depth).
    gl_Position.z -= 2.0 * EarthDepthBias * gl_Position.w;
    vertexDistance = FogShape == 0 ? length(pos) : max(length(pos.xz), abs(pos.y));
    vec2 lightUv = clamp((vec2(UV2) / 16.0 + 0.5) / 16.0, vec2(0.5 / 16.0), vec2(15.5 / 16.0));
    vertexColor = vec4(Color.rgb * texture(Sampler2, lightUv).rgb, Color.a);
    texCoord0 = UV0;
#ifdef EARTH_PATCH_MASK
    earthPosition = earthFrom + EarthPatchOrigin;
#endif
}
