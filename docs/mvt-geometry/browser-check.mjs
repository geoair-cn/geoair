import fs from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import {spawn} from 'node:child_process';

// 任务自有无头 Chromium，仅访问本地验收页，不使用用户浏览器配置或登录信息。
const options = {};
for (let i = 2; i < process.argv.length; i += 2) options[process.argv[i].slice(2)] = process.argv[i + 1];
if (!options.chrome || !options.output) throw new Error('参数：--chrome chrome.exe绝对路径 --output 证据目录 [--url http://127.0.0.1:18087/]');
const output = path.resolve(options.output);
await fs.mkdir(output, {recursive:true});
const temporaryRoot = path.resolve(os.tmpdir());
const profile = await fs.mkdtemp(path.join(temporaryRoot, 'mvt-geometry-browser-'));
const chrome = spawn(options.chrome, ['--headless=new', '--no-first-run', '--no-default-browser-check',
  '--disable-background-networking', '--disable-component-update', '--disable-sync',
  '--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader',
  '--remote-debugging-port=0', '--remote-debugging-address=127.0.0.1', `--user-data-dir=${profile}`,
  '--window-size=1400,1100', 'about:blank'], {windowsHide:true,stdio:['ignore','ignore','pipe']});
let websocket;
let nextId=0;
const pending = new Map();
const browserErrors=[];
const tileResponses=[];
const exitPromise = new Promise(resolve=>chrome.once('exit',resolve));
try {
  const devtools = await new Promise((resolve,reject)=>{
    let stderr='';
    const timeout=setTimeout(()=>reject(new Error('无头 Chromium 启动超时')),30000);
    chrome.once('error',reject);
    chrome.once('exit',code=>reject(new Error(`无头 Chromium 启动失败 ${code}`)));
    chrome.stderr.on('data',data=>{
      stderr+=data.toString();
      const match=stderr.match(/DevTools listening on (ws:\/\/[^\s]+)/);
      if(match){clearTimeout(timeout);resolve(match[1]);}
    });
  });
  websocket=new WebSocket(devtools);
  await new Promise((resolve,reject)=>{websocket.addEventListener('open',resolve,{once:true});websocket.addEventListener('error',reject,{once:true});});
  websocket.addEventListener('message',event=>{
    const message=JSON.parse(event.data);
    if(message.id){const item=pending.get(message.id);if(item){pending.delete(message.id);clearTimeout(item.timeout);message.error?item.reject(new Error(message.error.message)):item.resolve(message.result);}}
    else if(message.method==='Runtime.exceptionThrown')browserErrors.push(message.params.exceptionDetails.text);
    else if(message.method==='Network.responseReceived' && message.params.response.url.includes('/tiles/'))tileResponses.push({url:message.params.response.url,status:message.params.response.status});
  });
  function send(method,params={},sessionId){
    return new Promise((resolve,reject)=>{
      const id=++nextId;
      const timeout=setTimeout(()=>{pending.delete(id);reject(new Error(`CDP 超时 ${method}`));},30000);
      pending.set(id,{resolve,reject,timeout});
      websocket.send(JSON.stringify({id,method,params,...(sessionId?{sessionId}:{})}));
    });
  }
  const {targetId}=await send('Target.createTarget',{url:'about:blank'});
  const {sessionId}=await send('Target.attachToTarget',{targetId,flatten:true});
  const pageSend=(method,params={})=>send(method,params,sessionId);
  await pageSend('Page.enable');await pageSend('Runtime.enable');await pageSend('Network.enable');
  await pageSend('Emulation.setDeviceMetricsOverride',{width:1400,height:1100,deviceScaleFactor:1,mobile:false});
  await pageSend('Page.navigate',{url:options.url||'http://127.0.0.1:18087/'});
  async function evaluate(expression){
    const result=await pageSend('Runtime.evaluate',{expression,awaitPromise:true,returnByValue:true});
    if(result.exceptionDetails)throw new Error(result.exceptionDetails.text);
    return result.result.value;
  }
  async function waitFor(expression){
    const started=Date.now();
    while(Date.now()-started<30000){if(await evaluate(expression))return;await new Promise(resolve=>setTimeout(resolve,200));}
    throw new Error(`页面状态等待超时 ${expression}`);
  }
  await waitFor('Boolean(window.mvtAcceptanceMap && window.mvtAcceptanceMap.isStyleLoaded() && window.mvtAcceptance)');
  const results=[];
  for(const zoom of [2,3,4,5]){
    await evaluate(`document.getElementById('zoom').value='${zoom}';window.mvtAcceptanceMap.jumpTo({center:[10,-8],zoom:${zoom}});true`);
    await waitFor(`window.mvtAcceptance && window.mvtAcceptance.zoom===${zoom} && window.mvtAcceptanceMap.loaded()`);
    // 让标准 symbol 的放置动画完成，截图与查询使用同一渲染状态。
    await new Promise(resolve=>setTimeout(resolve,500));
    const result=await evaluate(`({summary:window.mvtAcceptance,rendered:window.mvtAcceptanceMap.queryRenderedFeatures({layers:['labels']}).map(f=>({id:f.properties.id,name:f.properties['名称'],coordinate:f.geometry.coordinates})),webgl:Boolean(window.mvtAcceptanceMap.getCanvas().getContext('webgl')||window.mvtAcceptanceMap.getCanvas().getContext('webgl2'))})`);
    const screenshot=await pageSend('Page.captureScreenshot',{format:'png',captureBeyondViewport:false});
    await fs.writeFile(path.join(output,`symbol-z${zoom}.png`),Buffer.from(screenshot.data,'base64'));
    const ids=[...new Set(result.rendered.map(feature=>feature.id))];
    if(ids.length!==2||result.summary.errors.length||!result.webgl)throw new Error(`z${zoom} 标准 symbol 显示异常 ${JSON.stringify(result)}`);
    if(Object.values(result.summary.anchors).some(item=>item.coordinates.length!==1))throw new Error(`z${zoom} 同一 ID 出现不同锚点`);
    results.push(result);
  }
  // 实际切换原始面和真实边界，确认预览的确加载对应 PBF，而非仅切换标签文字。
  for(const mode of ['ORIGINAL','BOUNDARY']){
    await evaluate(`document.getElementById('mode').value='${mode}';document.getElementById('mode').dispatchEvent(new Event('change'));true`);
    await waitFor(`window.mvtAcceptance && window.mvtAcceptance.mode==='${mode}' && window.mvtAcceptanceMap.loaded()`);
    const types=await evaluate(`window.mvtAcceptanceMap.querySourceFeatures('features',{sourceLayer:'features'}).map(f=>f.geometry.type)`);
    if(!types.length||types.some(type=>mode==='ORIGINAL'?!/Polygon$/.test(type):!/LineString$/.test(type)))throw new Error(`${mode} 未返回预期几何类型 ${JSON.stringify(types)}`);
    const screenshot=await pageSend('Page.captureScreenshot',{format:'png',captureBeyondViewport:false});
    await fs.writeFile(path.join(output,`${mode.toLowerCase()}-z5.png`),Buffer.from(screenshot.data,'base64'));
    results.push({mode,geometryTypes:[...new Set(types)]});
  }
  // Mapbox 的瓦片请求由 worker 发起，主页面 CDP 事件不保证覆盖；不将零事件误记为零请求。
  const report={browser:await send('Browser.getVersion'),method:'独立无头 Chromium + SwiftShader，标准 Mapbox GL JS symbol 与正常碰撞设置',results,browserErrors,
    networkCoverage:'主页面 CDP 事件；不覆盖 Mapbox worker 全部请求。真实加载以 PBF 解码与地图源查询确认。',
    observedMainFrameTileResponses:tileResponses};
  await fs.writeFile(path.join(output,'browser-results.json'),JSON.stringify(report,null,2),'utf8');
  process.stdout.write(JSON.stringify(report,null,2)+'\n');
  await send('Browser.close');
} finally {
  websocket?.close();
  if(chrome.exitCode===null)chrome.kill();
  await Promise.race([exitPromise,new Promise(resolve=>setTimeout(resolve,5000))]);
  for(const item of pending.values()){clearTimeout(item.timeout);item.reject(new Error('浏览器已关闭'));}
  // 仅删除本脚本创建的 profile，避免触碰用户配置与其他任务目录。
  const resolved=path.resolve(profile);
  if(!resolved.startsWith(temporaryRoot+path.sep)||!path.basename(resolved).startsWith('mvt-geometry-browser-'))throw new Error('临时 profile 路径校验失败');
  await fs.rm(resolved,{recursive:true,force:true,maxRetries:5,retryDelay:200});
}
