const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const payloads = [];
class Peer {
    constructor(config = {}) { this.config = config; this.connectionState = 'new'; }
    getConfiguration() { return this.config; }
    setConfiguration(config) { if (config.invalid) throw Error('invalid'); this.config = config; }
    addEventListener() {}
}
let tick;
const window = { RTCPeerConnection: Peer, taranTurn: { postMessage: p => payloads.push(JSON.parse(p)) } };
const context = vm.createContext({ window, setInterval: f => { tick = f; } });
const script = fs.readFileSync(path.join(__dirname, '../../app/src/main/assets/custom-turn-capture.js'), 'utf8');
vm.runInContext(script, context);
const pc = new window.RTCPeerConnection({iceServers: [{urls: 'stun:ignored.example'}]});
assert(pc instanceof Peer);
assert.equal(payloads.length, 0);
pc.setConfiguration({iceServers: [
    {urls: ['turn:relay.example:3478?transport=udp', 'stun:ignored.example'], username: 'guest', credential: 'secret'},
    {urls: 'turns:secure.example:443', username: 'guest2', credential: 'secret2'},
    {urls: 'turn:ignored.example', username: 'guest', credential: {oauth: 'unsupported'}}
]});
assert.equal(payloads.length, 1);
assert.equal(payloads[0].length, 2);
assert.deepEqual(payloads[0][0].urls, ['turn:relay.example:3478?transport=udp']);
assert.equal(payloads[0][1].credential, 'secret2');
tick(); assert.equal(payloads.length, 1, 'unchanged secrets must not be retransmitted');
pc.setConfiguration({iceServers:[{urls:'turn:rotated.example',username:'rotated',credential:'new-secret'}]});
assert.equal(payloads.length, 2, 'credential rotation must be captured');
assert.throws(() => pc.setConfiguration({invalid:true}));
assert.equal(payloads.length, 2, 'failed native calls must preserve browser semantics');
pc.setConfiguration({iceServers:[{urls:'turn:relay.example',username:'u',credential:'p'.repeat(70000)}]});
assert.equal(payloads.length, 2, 'oversized snapshots must not cross the bridge');
vm.runInContext(script, context);
assert.equal(payloads.length, 2, 'script must be idempotent');
console.log('Custom capture: construction, configuration updates, TURN filtering, secret bounds, rotation and browser semantics passed');
