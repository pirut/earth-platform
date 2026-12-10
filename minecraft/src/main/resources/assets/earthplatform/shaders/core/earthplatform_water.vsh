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
