import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';

// 只读、仅监听本机；依赖和真实瓦片目录显式传入，不复制第三方大库到仓库。
const options = {};
for (let i = 2; i < process.argv.length; i += 2) {
  if (!process.argv[i].startsWith('--') || process.argv[i + 1] === undefined) {
    throw new Error('参数格式：--mapbox-dir 路径 --glyphs-dir 路径 --tiles-root 路径 [--port 18087]');
  }
  options[process.argv[i].slice(2)] = process.argv[i + 1];
}
for (const name of ['mapbox-dir', 'glyphs-dir', 'tiles-root']) {
  if (!options[name] || !fs.statSync(options[name]).isDirectory()) throw new Error(`缺少有效目录 ${name}`);
}
const base = path.dirname(fileURLToPath(import.meta.url));
const roots = {
  '/mapbox/': path.resolve(options['mapbox-dir']),
  '/glyphs/': path.resolve(options['glyphs-dir']),
  '/tiles/': path.resolve(options['tiles-root'])
};
const config = {
  layer: options.layer || 'features',
  idField: options['id-field'] || 'id',
  nameField: options['name-field'] || '名称',
  minzoom: Number(options.minzoom || 2),
  maxzoom: Number(options.maxzoom || 5)
};
const types = {'.html': 'text/html; charset=utf-8', '.js': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8', '.json': 'application/json; charset=utf-8', '.pbf': 'application/x-protobuf'};
const server = http.createServer((req, res) => {
  res.setHeader('Cache-Control', 'no-store');
  if (req.method !== 'GET' && req.method !== 'HEAD') {res.writeHead(405).end(); return;}
  let url;
  try {url = decodeURIComponent(new URL(req.url, 'http://localhost').pathname);} catch {res.writeHead(400).end(); return;}
  if (url === '/config.json') {
    res.setHeader('Content-Type', types['.json']); res.end(JSON.stringify(config)); return;
  }
  let file;
  if (url === '/' || url === '/preview.html') file = path.join(base, 'preview.html');
  else {
    const mount = Object.keys(roots).find(prefix => url.startsWith(prefix));
    if (!mount) {res.writeHead(404).end(); return;}
    const root = roots[mount];
    file = path.resolve(root, url.slice(mount.length));
    if (!file.startsWith(root + path.sep)) {res.writeHead(403).end(); return;}
  }
  fs.stat(file, (error, stat) => {
    if (error || !stat.isFile()) {res.writeHead(url.startsWith('/tiles/') ? 204 : 404).end(); return;}
    res.setHeader('Content-Type', types[path.extname(file)] || 'application/octet-stream');
    if (file.endsWith('.pbf')) {
      const fd = fs.openSync(file, 'r'); const magic = Buffer.alloc(2); fs.readSync(fd, magic, 0, 2, 0); fs.closeSync(fd);
      if (magic[0] === 0x1f && magic[1] === 0x8b) res.setHeader('Content-Encoding', 'gzip');
    }
    res.setHeader('Content-Length', stat.size);
    if (req.method === 'HEAD') res.end(); else fs.createReadStream(file).pipe(res);
  });
});
server.listen(Number(options.port || 18087), '127.0.0.1', () => {
  process.stdout.write(`MVT preview http://127.0.0.1:${server.address().port}/\n`);
});
for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => server.close(() => process.exit(0)));
