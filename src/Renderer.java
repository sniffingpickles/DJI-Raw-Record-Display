package dev.oa4.loop;

import static android.opengl.EGL14.*;
import static android.opengl.GLES20.*;
import static dev.oa4.loop.Wire.*;

import android.graphics.SurfaceTexture;
import android.opengl.*;
import android.os.*;
import android.view.Surface;
import java.nio.*;
import java.util.concurrent.*;

/** Import the decoder's external texture once and draw it onto both window surfaces. */
final class Renderer implements AutoCloseable {
  EGLDisplay d;
  EGLContext ctx;
  EGLSurface screen, wire;
  SurfaceTexture texture;
  Surface decoder;
  int program, sampler, transform;
  FloatBuffer quad;
  final float[] matrix = new float[16];
  final Semaphore available = new Semaphore(0);
  final HandlerThread frames = new HandlerThread("Loop-frame-signal");

  int shader(int kind, String src) throws Exception {
    int key = glCreateShader(kind);
    glShaderSource(key, src);
    glCompileShader(key);
    int[] v = new int[1];
    glGetShaderiv(key, GL_COMPILE_STATUS, v, 0);
    require(v[0] == 1, "Could not prepare preview shader.");
    return key;
  }

  void init(Surface display, Surface target) throws Exception {
    d = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    require(eglInitialize(d, null, 0, null, 0), "Cannot initialize the phone GPU.");
    int[] opts = {
      EGL_RED_SIZE,
      8,
      EGL_GREEN_SIZE,
      8,
      EGL_BLUE_SIZE,
      8,
      EGL_ALPHA_SIZE,
      8,
      EGL_SURFACE_TYPE,
      EGL_WINDOW_BIT,
      EGL_RENDERABLE_TYPE,
      EGL_OPENGL_ES2_BIT,
      0x3142,
      1,
      EGL_NONE
    };
    EGLConfig[] cfg = new EGLConfig[1];
    int[] n = new int[1];
    require(
        eglChooseConfig(d, opts, 0, cfg, 0, 1, n, 0) && n[0] == 1, "No recordable EGL surface.");
    ctx =
        eglCreateContext(
            d, cfg[0], EGL_NO_CONTEXT, new int[] {EGL_CONTEXT_CLIENT_VERSION, 2, EGL_NONE}, 0);
    int[] end = {EGL_NONE};
    screen = eglCreateWindowSurface(d, cfg[0], display, end, 0);
    wire = eglCreateWindowSurface(d, cfg[0], target, end, 0);
    require(eglMakeCurrent(d, wire, wire, ctx), "No encoder surface.");
    program = glCreateProgram();
    glAttachShader(
        program,
        shader(
            GL_VERTEX_SHADER,
            "attribute vec4 v;uniform mat4 tx;varying vec2 uv;void"
                + " main(){gl_Position=vec4(v.xy,0.,1.);uv=(tx*vec4(v.zw,0.,1.)).xy;}"));
    glAttachShader(
        program,
        shader(
            GL_FRAGMENT_SHADER,
            "#extension GL_OES_EGL_image_external : require\n"
                + "precision mediump float;varying vec2 uv;uniform samplerExternalOES img;void"
                + " main(){gl_FragColor=texture2D(img,uv);}"));
    glBindAttribLocation(program, 0, "v");
    glLinkProgram(program);
    glGetProgramiv(program, GL_LINK_STATUS, n, 0);
    require(n[0] == 1, "Preview shader failed.");
    glUseProgram(program);
    transform = glGetUniformLocation(program, "tx");
    sampler = glGetUniformLocation(program, "img");
    glUniform1i(sampler, 0);
    float[] data = {-1, -1, 0, 0, 1, -1, 1, 0, -1, 1, 0, 1, 1, 1, 1, 1};
    quad = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer();
    quad.put(data);
    quad.position(0);
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(0, 4, GL_FLOAT, false, 0, quad);
    glGenTextures(1, n, 0);
    int targetId = GLES11Ext.GL_TEXTURE_EXTERNAL_OES;
    glBindTexture(targetId, n[0]);
    glTexParameteri(targetId, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(targetId, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(targetId, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(targetId, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    texture = new SurfaceTexture(n[0]);
    texture.setDefaultBufferSize(1920, 1080);
    frames.start();
    texture.setOnFrameAvailableListener(st -> available.release(), new Handler(frames.getLooper()));
    decoder = new Surface(texture);
  }

  final int[] dims = new int[2];

  void draw(long presentationNs) throws Exception {
    require(available.tryAcquire(1500, TimeUnit.MILLISECONDS), "Decoder surface stalled.");
    texture.updateTexImage();
    texture.getTransformMatrix(matrix);
    glUniformMatrix4fv(transform, 1, false, matrix, 0);
    require(eglMakeCurrent(d, wire, wire, ctx), "Encoder surface closed.");
    glViewport(0, 0, 1920, 1080);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    EGLExt.eglPresentationTimeANDROID(d, wire, presentationNs);
    require(eglSwapBuffers(d, wire), "Encoder stopped accepting frames.");
    require(eglMakeCurrent(d, screen, screen, ctx), "Preview surface closed.");
    eglQuerySurface(d, screen, EGL_WIDTH, dims, 0);
    eglQuerySurface(d, screen, EGL_HEIGHT, dims, 1);
    glViewport(0, 0, dims[0], dims[1]);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    require(eglSwapBuffers(d, screen), "Preview was detached.");
  }

  public void close() {
    if (decoder != null) decoder.release();
    if (texture != null) texture.release();
    if (frames.isAlive()) frames.quitSafely();
    if (d != null && d != EGL_NO_DISPLAY) {
      eglMakeCurrent(d, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
      if (screen != null) eglDestroySurface(d, screen);
      if (wire != null) eglDestroySurface(d, wire);
      if (ctx != null) eglDestroyContext(d, ctx);
      eglReleaseThread();
      eglTerminate(d);
    }
  }
}
