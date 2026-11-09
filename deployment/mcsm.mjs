// Optional same-host MCSManager deployment helper (Node.js 22+).
// Configure config/deployment.json or MCSM_ROOT / MCSM_DAEMON_ID / MCSM_INSTANCE_NAME.
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { randomUUID } from 'node:crypto';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const read = file => JSON.parse(fs.readFileSync(file, 'utf8').replace(/^\uFEFF/, ''));
const configFile = path.join(root, 'config/deployment.json');
const config = fs.existsSync(configFile) ? read(configFile) : {};
const mcsmRoot = process.env.MCSM_ROOT || config.mcsmRoot;
const daemonId = process.env.MCSM_DAEMON_ID || config.daemonId;
const nickname = process.env.MCSM_INSTANCE_NAME || config.instanceName || 'System-Monitor';
if (!mcsmRoot || !daemonId || !/^[a-zA-Z0-9-]+$/.test(daemonId)) {
  console.error('Configure mcsmRoot and daemonId in config/deployment.json (see the example), or set MCSM_ROOT and MCSM_DAEMON_ID.');
  process.exit(1);
}
const stateDir = path.join(root, '.cache/deployment');
fs.mkdirSync(stateDir, { recursive: true });
const remote = read(path.join(mcsmRoot, 'web/data/RemoteServiceConfig', `${daemonId}.json`));
if (!['localhost', '127.0.0.1', '::1'].includes(remote.ip)) throw Error('This helper only supports the local daemon');
const action = process.argv[2] || 'status';
if (!['register', 'configure', 'start', 'stop', 'status', 'report', 'logs'].includes(action)) throw Error('Unknown deployment command');
const endpoint = `ws://127.0.0.1:${remote.port}${(remote.prefix || '').replace(/\/$/, '')}/socket.io/?EIO=4&transport=websocket`;
const socket = new WebSocket(endpoint);
const pending = new Map();
let readyResolve, readyReject;
const ready = new Promise((resolve, reject) => { readyResolve = resolve; readyReject = reject; });
const connectionTimer = setTimeout(() => readyReject(Error('Daemon connection timed out')), 8000);
socket.addEventListener('error', () => readyReject(Error('Daemon connection failed')));
socket.addEventListener('message', event => {
  const text = String(event.data);
  if (text.startsWith('0')) socket.send('40');
  else if (text === '2') socket.send('3');
  else if (text.startsWith('40')) { clearTimeout(connectionTimer); readyResolve(); }
  else if (text.startsWith('42')) {
    const [name, packet] = JSON.parse(text.slice(2));
    const key = `${name}:${packet.uuid}`;
    const waiter = pending.get(key);
    if (waiter) {
      clearTimeout(waiter.timer); pending.delete(key);
      if (packet.status === 200) waiter.resolve(packet.data);
      else waiter.reject(Error(`Daemon command failed: ${name}`));
    }
  }
});

function request(name, data) {
  return new Promise((resolve, reject) => {
    const uuid = randomUUID();
    const key = `${name}:${uuid}`;
    const timer = setTimeout(() => { pending.delete(key); reject(Error(`Daemon request timed out: ${name}`)); }, 15000);
    pending.set(key, { resolve, reject, timer });
    socket.send('42' + JSON.stringify([name, { uuid, data }]));
  });
}

try {
  await ready;
  if (await request('auth', remote.apiKey) !== true) throw Error('Daemon authentication failed');
  const instances = await request('instance/overview');
  let instance = instances.find(i => i.config.nickname === nickname && path.resolve(i.config.cwd).toLowerCase() === root.toLowerCase());
  if (action === 'register' && !instance) {
    const config = read(path.join(mcsmRoot, 'daemon/data/InstanceConfig/global0001.json'));
    Object.assign(config, {
      nickname, cwd: root.replaceAll('\\', '/'), startCommand: 'cmd.exe /d /c start.bat', stopCommand: 'stop', stopTimeout: 30,
      createDatetime: Date.now(), lastDatetime: Date.now(),
      terminalOption: { haveColor: false, pty: false, ptyWindowCol: 140, ptyWindowRow: 40 },
      eventTask: { autoStart: false, autoRestart: true, autoRestartMaxTimes: 5, ignore: false }
    });
    fs.writeFileSync(path.join(stateDir, 'instance.json'), JSON.stringify(config, null, 2));
    instance = await request('instance/new', config);
  }
  if (!instance) throw Error('Monitor instance is not registered');
  const uuid = instance.instanceUuid;
  fs.writeFileSync(path.join(stateDir, 'instance-identity.json'), JSON.stringify({ daemonId, instanceUuid: uuid, nickname }, null, 2));
  if (action === 'configure') {
    await request('instance/update', { instanceUuid: uuid, config: { startCommand: 'cmd.exe /d /c start.bat', stopCommand: 'stop', stopTimeout: 30 } });
  } else if (action === 'start' || action === 'stop') {
    await request(`instance/${action === 'start' ? 'open' : 'stop'}`, { instanceUuids: [uuid] });
  } else if (action === 'report') {
    await request('instance/command', { instanceUuid: uuid, command: 'report' });
  } else if (action === 'logs') {
    console.log(await request('instance/outputlog', { instanceUuid: uuid }));
  }
  const detail = await request('instance/detail', { instanceUuid: uuid });
  if (action === 'register' || action === 'configure') fs.writeFileSync(path.join(stateDir, 'instance.json'), JSON.stringify(detail.config, null, 2));
  console.log(JSON.stringify({ nickname, instanceUuid: uuid, status: detail.status, cwd: detail.config.cwd, startCommand: detail.config.startCommand, stopCommand: detail.config.stopCommand }, null, 2));
} catch (error) {
  console.error(error.message);
  process.exitCode = 1;
} finally {
  clearTimeout(connectionTimer);
  for (const waiter of pending.values()) clearTimeout(waiter.timer);
  socket.close();
}
