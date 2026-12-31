// Executes the exported draw calls with WebGL and saves one screenshot per scene.
// Usage: node preview/render.js [directory]   (needs the "playwright" package and Chromium)
const { chromium } = require('playwright');
const fs = require('fs');
const path = require('path');

const dir = path.resolve(process.argv[2] || 'preview/out');
const data = JSON.parse(fs.readFileSync(path.join(dir, 'scenes.json'), 'utf8'));
const pictures = {};
for (const s of data.scenes) {
  pictures[s.picture] ??= 'data:image/png;base64,' + fs.readFileSync(path.join(dir, s.picture + '.png')).toString('base64');
}

async function draw({ scene, shaders, picture }) {
  const canvas = document.createElement('canvas');
  canvas.width = scene.width; canvas.height = scene.height;
  document.body.style.margin = '0';
  document.body.replaceChildren(canvas);
  const gl = canvas.getContext('webgl', { preserveDrawingBuffer: true, antialias: true, alpha: false });
  const program = (vs, fs) => {
    const p = gl.createProgram();
    for (const [type, src] of [[gl.VERTEX_SHADER, vs], [gl.FRAGMENT_SHADER, fs]]) {
      const s = gl.createShader(type);
      gl.shaderSource(s, src); gl.compileShader(s);
      if (!gl.getShaderParameter(s, gl.COMPILE_STATUS)) throw new Error(gl.getShaderInfoLog(s));
      gl.attachShader(p, s);
    }
    gl.linkProgram(p);
    if (!gl.getProgramParameter(p, gl.LINK_STATUS)) throw new Error(gl.getProgramInfoLog(p));
    return p;
  };
  const textured = program(shaders[0], shaders[1]);
  const colored = program(shaders[2], shaders[3]);
  const img = new Image(); img.src = picture; await img.decode();
  gl.bindTexture(gl.TEXTURE_2D, gl.createTexture());
  // The shader expects SurfaceTexture orientation: t = 1 at the top of the picture.
  gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, true);
  gl.pixelStorei(gl.UNPACK_COLORSPACE_CONVERSION_WEBGL, gl.NONE);
  gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGB, gl.RGB, gl.UNSIGNED_BYTE, img);
  for (const [k, v] of [[gl.TEXTURE_MIN_FILTER, gl.LINEAR], [gl.TEXTURE_MAG_FILTER, gl.LINEAR], [gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE], [gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE]]) gl.texParameteri(gl.TEXTURE_2D, k, v);
  gl.enable(gl.SCISSOR_TEST);
  const identity = [1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1];
  for (const { rect, draws } of scene.panes) {
    gl.viewport(...rect); gl.scissor(...rect);
    gl.depthMask(true);
    gl.clearColor(0, 0, 0, 1); gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT);
    for (const d of draws) {
      const tex = d.format === 'TEXTURED';
      const p = tex ? textured : colored;
      gl.useProgram(p);
      gl.uniformMatrix4fv(gl.getUniformLocation(p, 'uTransform'), false, d.m);
      if (tex) {
        gl.uniform4fv(gl.getUniformLocation(p, 'uQuadrant'), d.quadrant);
        gl.uniformMatrix4fv(gl.getUniformLocation(p, 'uTexMatrix'), false, identity);
      }
      gl.bindBuffer(gl.ARRAY_BUFFER, gl.createBuffer());
      gl.bufferData(gl.ARRAY_BUFFER, new Float32Array(d.v), gl.STATIC_DRAW);
      gl.bindBuffer(gl.ELEMENT_ARRAY_BUFFER, gl.createBuffer());
      gl.bufferData(gl.ELEMENT_ARRAY_BUFFER, new Uint16Array(d.i), gl.STATIC_DRAW);
      const layout = tex ? [['aPosition', 3], ['aUv', 2], ['aWeight', 1]] : [['aPosition', 3], ['aColor', 4]];
      const stride = layout.reduce((a, [, n]) => a + n * 4, 0);
      let offset = 0;
      for (let i = 0; i < 4; i++) gl.disableVertexAttribArray(i);
      for (const [name, n] of layout) {
        const a = gl.getAttribLocation(p, name);
        gl.enableVertexAttribArray(a);
        gl.vertexAttribPointer(a, n, gl.FLOAT, false, stride, offset);
        offset += n * 4;
      }
      gl[d.depth ? 'enable' : 'disable'](gl.DEPTH_TEST);
      gl[d.cull ? 'enable' : 'disable'](gl.CULL_FACE);
      if (d.blend === 'NONE') gl.disable(gl.BLEND);
      else {
        gl.enable(gl.BLEND);
        if (d.blend === 'ADD') gl.blendFunc(gl.ONE, gl.ONE); else gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA);
      }
      gl.drawElements(gl.TRIANGLES, d.i.length, gl.UNSIGNED_SHORT, 0);
    }
  }
  const err = gl.getError();
  if (err) throw new Error('GL error ' + err);
}

(async () => {
  const browser = await chromium.launch();
  for (const scene of data.scenes) {
    const page = await browser.newPage({ viewport: { width: scene.width, height: scene.height } });
    await page.evaluate(draw, { scene, shaders: data.shaders, picture: pictures[scene.picture] });
    await page.screenshot({ path: path.join(dir, scene.name + '.png') });
    await page.close();
    console.log(scene.name);
  }
  await browser.close();
})().catch((e) => { console.error(e); process.exit(1); });
