import {test} from 'node:test';
import assert from 'node:assert/strict';
import {randomUUID} from 'node:crypto';
import {readFileSync} from 'node:fs';
import {runInNewContext} from 'node:vm';

const asset = path => readFileSync(new URL('../kernel/runtime/skydive/' + path, import.meta.url), 'utf8');
const code = ['commands', 'android', 'session', 'peer']
  .map(name => asset(name + '.mjs').replace(/^import .*$/gm, '').replace(/^export /gm, '')).join('\n');

async function setup(repeatId = 1) {
  const sent = [], alarms = new Map();
  let seq = 0, ended = false, allowed = true;
  const receive = runInNewContext('const timing = ' + asset('timing.json') + ';\n' + code + '\nreceiveNative', {
    randomUUID, utf8Size:Buffer.byteLength, activate() {}, inputAccepted() {},
    alarm:(id, ms) => alarms.set(id, ms), cancelAlarm:id => alarms.delete(id),
    sendMessage:json => sent.push(JSON.parse(json)), endCall:() => { ended = true; },
    repeatAllowed:id => allowed && id === repeatId,
  });
  const event = data => receive({type:'event', value:JSON.stringify(data)});
  const accept = (item = sent.at(-1)) => event({type:'input.accepted', delivery:'inference_transport',
    client_event_id:item.event_id, submission_id:item.submission_id});
  const stop = (type = 'computer.stop') => event({type:'computer.commands', batch_seq:seq++,
    updates:[{op:'ready', command_id:String(seq), command:{type}}]});
  async function tick(ms) {
    const id = [...alarms].find(([, value]) => value === ms)?.[0];
    assert.ok(id, 'expected timer ' + ms);
    alarms.delete(id);
    await receive({type:'alarm', id});
  }
  await receive({type:'start', value:{id:'one', task:'check', repeatId}});
  await event({type:'session.created', session:{id:'one'}});
  await accept();
  return {receive, event, accept, stop, tick, alarms, sent, block:() => { allowed = false; },
    get ended() { return ended; }, get inputs() { return sent.filter(e => e.type === 'input.text.append'); }};
}

test('only a completed turn with acknowledged results repeats, with a fresh submission ID', async () => {
  const s = await setup();
  assert.equal(s.alarms.size, 0);
  await s.stop();
  await s.tick(5000);
  assert.equal(s.inputs.length, 1);
  await s.accept();
  await s.tick(1000);
  await s.accept();
  await s.stop();
  await s.accept();
  await s.tick(5000);
  assert.deepEqual(s.inputs.map(i => i.text), ['check', 'check', 'check']);
  assert.equal(new Set(s.inputs.map(i => i.submission_id)).size, 3);
  assert.equal(s.ended, false);
});

test('safety hold, blocked screen and cancel prevent automatic input', async () => {
  const s = await setup();
  await s.stop();
  await s.accept();
  await s.event({type:'computer.safety.started', check_id:'a'});
  await s.tick(5000);
  await s.event({type:'computer.safety.finished', check_id:'a', outcome:'allowed'});
  s.block();
  await s.tick(1000);
  await s.receive({type:'cancelRepeat'});
  assert.equal(s.alarms.size, 0);
  assert.equal(s.inputs.length, 1);
});

test('manual follow-up replaces the repeat and normal stop and hangup still close', async () => {
  const s = await setup();
  await s.stop();
  await s.accept();
  const manual = s.receive({type:'append', value:'new'});
  await s.accept();
  await manual;
  assert.equal(s.alarms.size, 0);
  await s.stop();
  assert.ok(s.ended);
  const other = await setup();
  await other.stop('computer.hangup');
  assert.ok(other.ended);
  assert.equal(other.alarms.size, 0);
});
