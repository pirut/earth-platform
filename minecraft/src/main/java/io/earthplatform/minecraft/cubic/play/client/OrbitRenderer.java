package io.earthplatform.minecraft.cubic.play.client;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import org.lwjgl.opengl.GL;

import static org.lwjgl.opengl.GL32C.*;

/**
 * Orthographic globe rendered directly into the GUI texture. A small page table
 * maps visible Mercator cells to resident tiles, including coarser ancestors.
 * All GL operations run on the render thread. No readback or full-frame upload.
 */
final class OrbitRenderer implements AutoCloseable {
    interface Tiles { int[] get(int level, int x, int y); }

    private static final int LAYERS = 96, UPLOAD_BUDGET = 4;
    private record Resident(int layer, int[] pixels) {}
    private final LinkedHashMap<Long, Resident> resident = new LinkedHashMap<>(128, .75f, true);
    private final int[] pages = new int[256 * 4];
    private int program, vao, target, base, atlas, table;

    private static final String VERTEX = """
            #version 150
            void main() {
                vec2 p = vec2(gl_VertexID == 1 ? 3.0 : -1.0, gl_VertexID == 2 ? 3.0 : -1.0);
                gl_Position = vec4(p, 0.0, 1.0);
            }
            """;

    private static final String FRAGMENT = """
            #version 150
            uniform vec3 view; // width, height, radius
            uniform vec3 origin; // sin latitude, cos latitude, longitude in turns + 0.5
            uniform float tiles;
            uniform ivec2 centreCell;
            uniform vec2 centreFraction;
            uniform sampler2D marble;
            uniform sampler2DArray relief;
            uniform isampler2D pages;
            out vec4 color;
            const float PI = 3.14159265359;

            vec3 surface(vec2 uv, float s, vec2 q, float front, float longitude) {
                if (tiles > 0.0 && abs(s) < 0.9961947) {
                    // Work relative to the centre cell. Adding a small building-scale offset to
                    // a global float coordinate loses texels by z17, especially at high latitudes.
                    float ds = -dot(q,q)/(1.0+front)*origin.x + q.y*origin.y;
                    float t = clamp(ds/(1.0-s*origin.x),-0.999999,0.999999);
                    float delta = abs(t)<0.001 ? t*(1.0+t*t/3.0) : 0.5*log((1.0+t)/(1.0-t));
                    vec2 merc = centreFraction + vec2(longitude,-delta)*tiles/(2.0*PI);
                    ivec2 cell = centreCell + ivec2(floor(merc));
                    cell.x = cell.x & (int(tiles)-1);
                    int key = (cell.x*31 + cell.y*131) & 255;
                    for (int i=0; i<96; ++i) {
                        ivec4 p = texelFetch(pages, ivec2((key+i)&255, 0), 0);
                        if (p.w == 0) break;
                        if (all(equal(cell, p.xy))) {
                            int scale = 1 << p.z;
                            vec2 local = (vec2(cell & ivec2(scale-1)) + fract(merc))/float(scale);
                            return textureLod(relief, vec3(local, float(p.w-1)), 0.0).rgb;
                        }
                    }
                }
                return textureLod(marble, uv, 0.0).rgb;
            }

            void main() {
                // The first row of a Minecraft GUI texture is at the top.
                vec2 q = (gl_FragCoord.xy - view.xy * 0.5) * vec2(1,-1) / view.z;
                float rho = length(q);
                vec3 sky = vec3(0.009, 0.019, 0.047);
                float edge = (rho - 1.0) * view.z;
                if (edge > 0.5) {
                    float star = fract(52.982 * fract(dot(floor(gl_FragCoord.xy), vec2(0.06711056,0.00583715))));
                    sky += smoothstep(0.998,1.0,star) * vec3(0.30,0.38,0.46);
                    sky += vec3(0.23,0.52,0.91) * exp(-edge / max(1.0,0.015*view.z));
                    color = vec4(sky,1);
                    return;
                }
                float z = sqrt(max(0.0, 1.0 - dot(q,q)));
                float s = clamp(z*origin.x + q.y*origin.y,-1.0,1.0);
                float east = z*origin.y - q.y*origin.x;
                float lon = east == 0.0 && q.x == 0.0 ? 0.0 : atan(q.x,east);
                vec2 uv = vec2(fract(origin.z + lon/(2.0*PI)), 0.5 - asin(s)/PI);
                vec3 albedo = surface(uv,s,q,z,lon);
                float light = 0.61 + 0.39*sqrt(z) + 0.13*dot(q,vec2(-0.7,0.7));
                // Ease into the out-of-bounds polar cap without drawing a hard disk.
                light *= 1.0 - 0.35*smoothstep(0.98480775, 1.0, abs(s));
                vec3 air = vec3(0.22,0.55,0.95);
                vec3 ground = albedo*light + air*(0.53*pow(1.0-z,4.0) + 0.08*(1.0-z));
                color = vec4(mix(ground, sky + air, smoothstep(-0.5,0.5,edge)),1);
            }
            """;

    OrbitRenderer(int[] pixels, int width, int height) {
        if (!GL.getCapabilities().OpenGL32 || glGetInteger(GL_MAX_TEXTURE_SIZE) < Math.max(width, height))
            throw new IllegalStateException("Globe textures unsupported");
        try (State ignored = new State()) {
            program = glCreateProgram();
            attach(GL_VERTEX_SHADER, VERTEX);
            attach(GL_FRAGMENT_SHADER, FRAGMENT);
            glLinkProgram(program);
            if (glGetProgrami(program, GL_LINK_STATUS) == 0) throw new IllegalStateException(glGetProgramInfoLog(program));
            glUseProgram(program);
            glUniform1i(uniform("marble"), 0);
            glUniform1i(uniform("relief"), 1);
            glUniform1i(uniform("pages"), 2);
            vao = glGenVertexArrays();
            target = glGenFramebuffers();
            base = create(GL_TEXTURE0, GL_TEXTURE_2D, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_REPEAT);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, width, height, 0, GL_BGRA, GL_UNSIGNED_INT_8_8_8_8_REV, pixels);
            checkStorage(GL_TEXTURE_2D);
            atlas = create(GL_TEXTURE1, GL_TEXTURE_2D_ARRAY, GL_LINEAR);
            glTexImage3D(GL_TEXTURE_2D_ARRAY, 0, GL_RGBA8, 256, 256, LAYERS, 0, GL_RGBA, GL_UNSIGNED_BYTE, 0L);
            checkStorage(GL_TEXTURE_2D_ARRAY);
            table = create(GL_TEXTURE2, GL_TEXTURE_2D, GL_NEAREST);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA32I, 256, 1, 0, GL_RGBA_INTEGER, GL_INT, 0L);
            checkStorage(GL_TEXTURE_2D);
        } catch (RuntimeException failure) {
            close();
            throw failure;
        }
    }

    private static void checkStorage(int type) {
        if (glGetTexLevelParameteri(type, 0, GL_TEXTURE_WIDTH) == 0) throw new IllegalStateException("Globe allocation failed");
    }

    private int uniform(String name) { return glGetUniformLocation(program, name); }

    private void attach(int type, String source) {
        int shader = glCreateShader(type);
        try {
            glShaderSource(shader, source);
            glCompileShader(shader);
            if (glGetShaderi(shader, GL_COMPILE_STATUS) == 0) throw new IllegalStateException(glGetShaderInfoLog(shader));
            glAttachShader(program, shader);
        } finally {
            glDeleteShader(shader);
        }
    }

    private static int create(int unit, int type, int filter) {
        glActiveTexture(unit);
        int id = glGenTextures();
        glBindTexture(type, id);
        glTexParameteri(type, GL_TEXTURE_MIN_FILTER, filter);
        glTexParameteri(type, GL_TEXTURE_MAG_FILTER, filter);
        glTexParameteri(type, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(type, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        return id;
    }

    /** Returns true when another frame is needed to finish the budgeted uploads. */
    boolean draw(int destination, int w, int h, double lat, double lon, double radius,
                 int level, List<Long> visible, Tiles tiles) {
        try (State ignored = new State()) {
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, target);
            glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, destination, 0);
            if (glCheckFramebufferStatus(GL_DRAW_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE)
                throw new IllegalStateException("Globe target unavailable");
            glViewport(0, 0, w, h);
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_2D, base);
            glActiveTexture(GL_TEXTURE2);
            glBindTexture(GL_TEXTURE_2D, table);
            glActiveTexture(GL_TEXTURE1);
            glBindTexture(GL_TEXTURE_2D_ARRAY, atlas);
            boolean more = update(level, visible, tiles);
            glUseProgram(program);
            glUniform3f(uniform("view"), w, h, (float) radius);
            double phi = Math.toRadians(lat);
            glUniform3f(uniform("origin"), (float) Math.sin(phi), (float) Math.cos(phi), (float) (lon/360 + .5));
            glUniform1f(uniform("tiles"), visible.isEmpty() ? 0 : 1 << level);
            double mx = io.earthplatform.geography.globe.MapPixels.x(lon,level);
            double my = io.earthplatform.geography.globe.MapPixels.y(lat,level);
            glUniform2i(uniform("centreCell"),(int) Math.floor(mx),(int) Math.floor(my));
            glUniform2f(uniform("centreFraction"),(float) (mx-Math.floor(mx)),(float) (my-Math.floor(my)));
            glBindVertexArray(vao);
            glDrawArrays(GL_TRIANGLES, 0, 3);
            return more;
        }
    }

    // Touch layers in priority order. At most LAYERS distinct cells are used,
    // so no page already published in this pass can be selected for eviction.
    private boolean update(int level, List<Long> visible, Tiles tiles) {
        if (visible.isEmpty()) return false;
        Arrays.fill(pages, 0);
        int remaining = UPLOAD_BUDGET;
        boolean more = false;
        for (int i = 0; i < Math.min(LAYERS, visible.size()); i++) {
            long cell = visible.get(i);
            int x = (int) (cell >>> 29 & 0x1FFFFFFF), y = (int) (cell & 0x1FFFFFFF);
            for (int z = level; z >= GlobeImagery.MIN_DETAIL; z--) {
                int shift = level - z;
                int tx = x >> shift, ty = y >> shift;
                long key = GlobeImagery.key(z, tx, ty);
                int[] pixels = tiles.get(z, tx, ty);
                if (pixels == null) continue;
                Resident found = resident.get(key);
                int layer;
                if (found == null || found.pixels != pixels) {
                    if (remaining == 0) {
                        more = true;
                        continue;
                    }
                    remaining--;
                    layer = found != null ? found.layer : resident.size() < LAYERS ? resident.size()
                            : resident.pollFirstEntry().getValue().layer;
                    glTexSubImage3D(GL_TEXTURE_2D_ARRAY, 0, 0, 0, layer, 256, 256, 1,
                            GL_BGRA, GL_UNSIGNED_INT_8_8_8_8_REV, pixels);
                    resident.put(key, new Resident(layer,pixels));
                } else layer = found.layer;
                int index = (x*31 + y*131) & 255;
                while (pages[4*index+3] != 0) index = (index+1) & 255;
                pages[4*index] = x;
                pages[4*index+1] = y;
                pages[4*index+2] = shift;
                pages[4*index+3] = layer+1;
                break;
            }
        }
        glActiveTexture(GL_TEXTURE2);
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, 256, 1, GL_RGBA_INTEGER, GL_INT, pages);
        return more;
    }

    /** Detach all previous layer pixels without GL work; call on the render thread when toggling. */
    void invalidate() { resident.clear(); }

    @Override public void close() {
        glDeleteTextures(base);
        glDeleteTextures(atlas);
        glDeleteTextures(table);
        glDeleteFramebuffers(target);
        glDeleteVertexArrays(vao);
        if (program != 0) glDeleteProgram(program);
        base = atlas = table = target = vao = program = 0;
        resident.clear();
    }

    /** Raw GL calls bypass Minecraft's state cache, so restore every changed binding. */
    private static final class State implements AutoCloseable {
        private static final int[] FLAGS = {GL_DEPTH_TEST, GL_BLEND, GL_CULL_FACE, GL_SCISSOR_TEST,
                GL_FRAMEBUFFER_SRGB, GL_RASTERIZER_DISCARD, GL_COLOR_LOGIC_OP};
        private static final int[] UNPACK = {GL_UNPACK_ROW_LENGTH, GL_UNPACK_SKIP_ROWS, GL_UNPACK_SKIP_PIXELS,
                GL_UNPACK_SKIP_IMAGES, GL_UNPACK_IMAGE_HEIGHT, GL_UNPACK_SWAP_BYTES, GL_UNPACK_ALIGNMENT};
        private final int program = glGetInteger(GL_CURRENT_PROGRAM), vao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
        private final int active = glGetInteger(GL_ACTIVE_TEXTURE), target = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        private final int buffer = glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING);
        private final int[] viewport = new int[4], mask = new int[4], unpack = new int[UNPACK.length];
        private final boolean[] enabled = new boolean[FLAGS.length];
        private final int[] sampler = new int[3];
        private final boolean samplers = GL.getCapabilities().OpenGL33;
        private final int base, atlas, table;

        State() {
            glGetIntegerv(GL_VIEWPORT, viewport);
            glGetIntegerv(GL_COLOR_WRITEMASK, mask);
            glColorMask(true, true, true, true);
            for (int i = 0; i < FLAGS.length; i++) {
                enabled[i] = glIsEnabled(FLAGS[i]);
                if (enabled[i]) glDisable(FLAGS[i]);
            }
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
            for (int i=0; i<UNPACK.length; i++) {
                unpack[i] = glGetInteger(UNPACK[i]);
                glPixelStorei(UNPACK[i], UNPACK[i] == GL_UNPACK_ALIGNMENT ? 4 : 0);
            }
            if (samplers) for (int i=0; i<3; i++) {
                glActiveTexture(GL_TEXTURE0+i);
                sampler[i] = glGetInteger(org.lwjgl.opengl.GL33C.GL_SAMPLER_BINDING);
                org.lwjgl.opengl.GL33C.glBindSampler(i, 0);
            }
            glActiveTexture(GL_TEXTURE0);
            base = glGetInteger(GL_TEXTURE_BINDING_2D);
            glActiveTexture(GL_TEXTURE1);
            atlas = glGetInteger(GL_TEXTURE_BINDING_2D_ARRAY);
            glActiveTexture(GL_TEXTURE2);
            table = glGetInteger(GL_TEXTURE_BINDING_2D);
        }

        @Override public void close() {
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, target);
            glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
            glColorMask(mask[0]!=0, mask[1]!=0, mask[2]!=0, mask[3]!=0);
            glUseProgram(program);
            glBindVertexArray(vao);
            for (int i=0; i<FLAGS.length; i++) if (enabled[i]) glEnable(FLAGS[i]);
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, buffer);
            for (int i=0; i<UNPACK.length; i++) glPixelStorei(UNPACK[i], unpack[i]);
            if (samplers) for (int i=0; i<3; i++) org.lwjgl.opengl.GL33C.glBindSampler(i, sampler[i]);
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_2D, base);
            glActiveTexture(GL_TEXTURE1);
            glBindTexture(GL_TEXTURE_2D_ARRAY, atlas);
            glActiveTexture(GL_TEXTURE2);
            glBindTexture(GL_TEXTURE_2D, table);
            glActiveTexture(active);
        }
    }
}
