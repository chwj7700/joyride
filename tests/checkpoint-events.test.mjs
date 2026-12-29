import {test} from 'node:test';
import assert from 'node:assert/strict';
import {randomUUID} from 'node:crypto';
import {readFileSync} from 'node:fs';
import {runInNewContext} from 'node:vm';

// Load the exact modules and global callbacks used by the QuickJS host.
const asset = file => readFileSync(new URL('../kernel/runtime/skydive/' + file, import.meta.url), 'utf8');
const code = ['commands','android','session','peer']
  .map(name => asset(name + '.mjs').replace(/^import .*$/gm, '').replace(/^export /gm, '')).join('\n');

async function phone() {
  let stamp = 0, seq = 0;
  const log = [], sent = [], dispatches = [];
  const receive = runInNewContext('const timing = ' + asset('timing.json') + ';\n' + code + '\nreceiveNative', {
    randomUUID, utf8Size:Buffer.byteLength, activate() {}, inputAccepted() {}, alarm() {}, cancelAlarm() {},
    sendMessage:json => sent.push(JSON.parse(json)), endCall() {},
    recordPendingAction:kind => log.push(['pending', kind]),
    recordActionResult:(status, kind) => log.push([status, kind]),
    recordAgentReply:text => log.push(['reply', text]),
    dispatch(id, method) {
      log.push(['dispatch', method]);
      dispatches.push(id);
    },
  });
  const event = body => receive({type:'event', value:JSON.stringify(body)});
  const frame = () => receive({type:'frame', value:{
    frame_id:++stamp, width:540, height:1200, input_window:2, input_video_capture_ntp_ms:stamp,
  }});
  const run = (command, at = stamp) => event({type:'computer.commands', batch_seq:seq++,
    updates:[{command_id:String(seq), op:'ready', command, input_video_capture_ntp_ms:at}]});
  async function respond(value) {
    assert.equal(dispatches.length, 1);
    await receive({type:'reply', id:dispatches.shift(), value});
  }
  await receive({type:'start', value:{id:'one', task:'check', ink:true}});
  await event({type:'session.created', session:{id:'one'}});
  await event({type:'input.accepted', delivery:'inference_transport',
    client_event_id:sent[0].event_id, submission_id:sent[0].submission_id});
  await frame();
  return {log, sent, run, frame, event, respond};
}

test('resume records dispatch before the effect, then its local result without sensitive arguments', async () => {
  const p = await phone();
  const writing = p.run({type:'computer.text', text:'PRIVATE EDIT'});
  assert.deepEqual(p.log, [['pending','text'], ['dispatch','type_text']]);
  const other = p.run({type:'computer.hotkey', name:'back'});
  await p.respond(true);
  await Promise.all([writing, other]);
  assert.deepEqual(p.log.slice(2), [['succeeded','text'], ['skipped','back']]);
  assert.deepEqual(p.sent[1].results, [{command_id:'1',status:'succeeded'}]);
  assert.deepEqual(p.sent[2].results, [{command_id:'2',status:'skipped',code:'stale_context'}]);
  await p.frame();
  const search = p.run({type:'computer.hotkey', name:'spotlight'});
  await p.respond(false);
  await search;
  await p.frame();
  await p.run({type:'PRIVATE METHOD', key:'PRIVATE KEY'});
  assert.deepEqual(p.log.slice(4), [
    ['pending','search'], ['dispatch','press_key'], ['skipped','search'], ['failed','other'],
  ]);
  assert.ok(!JSON.stringify(p.log).includes('PRIVATE'));
});

test('resume captures only accepted status, label and text-annotation bubbles', async () => {
  const p = await phone();
  const status = text => p.event({type:'computer.label.updated', label:{text}});
  const label = text => p.run({type:'computer.label', text});
  const caption = text => p.run({type:'computer.ink', tool:'text1', text, points:['1,2']});
  for (const show of [status, label, caption]) {
    for (const accepted of [false, true]) {
      const showing = show(accepted ? '작업 결과' : 'rejected');
      await p.respond(accepted);
      await showing;
    }
  }
  await p.run({type:'computer.label', text:'stale'}, 18);
  await p.run({type:'computer.label', text:'   '});
  assert.deepEqual(p.log.filter(([event]) => event === 'reply'), Array(3).fill(['reply','작업 결과']));
  assert.deepEqual(p.log.filter(([event]) => event === 'succeeded'), Array(2).fill(['succeeded','reply']));
  assert.deepEqual(p.log.slice(-2), [['skipped','reply'], ['failed','reply']]);
});

test('a terminal event during a tap never invents a result for that tap', async () => {
  const p = await phone();
  const move = p.run({type:'computer.move', x:{absolute:77}, y:{absolute:189}});
  await p.respond(true);
  await move;
  const tap = p.run({type:'computer.click', button:'left'});
  await p.run({type:'computer.hangup'});
  assert.deepEqual(p.log, [
    ['dispatch','skydive_cursor'], ['succeeded','move'],
    ['pending','tap'], ['dispatch','click'], ['succeeded','hangup'],
  ]);
  await p.respond(true);
  await assert.rejects(tap, /closed/i);
  assert.deepEqual(p.log.at(-1), ['succeeded', 'hangup']);
});
