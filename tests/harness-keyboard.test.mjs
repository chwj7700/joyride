import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {runInNewContext} from 'node:vm';
import {openSkydive} from '../kernel/runtime/skydive/android.mjs';

const press = key => ({type:'computer.press', key});
const character = value => ({type:'computer.press', character:value});
const back = {type:'computer.hotkey', name:'back'};

async function phone(ack = () => true) {
  const sent = [];
  let id = 0, batch = 0, stamp = 0;
  const stream = await openSkydive('phone', async (_, {method, params}) => {
    if (method === 'skydive_open') return {foreground:true, app:'phone', stream_id:'live'};
    if (method === 'skydive_frame') return {
      frame_id:++stamp, input_video_capture_ntp_ms:stamp, input_window:2,
      width:540, height:1200, mimeType:'video/avc', data:true,
    };
    if (method === 'skydive_stop') return true;
    sent.push({method, ...params});
    return ack(method);
  }, undefined, {sessionId:'test'});
  const frame = () => stream.next({video:true});
  await frame();
  return {sent, frame, stream, async run(...commands) {
    const updates = commands.map(command => ({
      op:'ready', command_id:String(++id), command, input_video_capture_ntp_ms:stamp,
    }));
    const {results} = await stream.receive({type:'computer.commands', batch_seq:batch++, updates});
    return results.map(result => result.status);
  }};
}

test('Android character presses send literal Unicode and punctuation, including guarded replacements', async () => {
  const {sent, frame, stream, run} = await phone();
  for (const value of ['한', '字', '😊', '@', '+', ' ']) {
    assert.deepEqual(await run(press('cmd+a'), character(value), character('z')),
      ['succeeded', 'succeeded', 'skipped']);
    assert.deepEqual(sent.at(-1), {
      app:'phone', method:'type_text', text:value, input_window:2, stream_id:'live', require_selection:true,
    });
    await frame();
  }
  assert.deepEqual(await run(press('Space')), ['succeeded']);
  assert.equal(sent.at(-1).text, ' ');
  await stream.stop();
});

test('invalid characters, ambiguous Back, and system chords never reach the phone', async () => {
  const {sent, frame, stream, run} = await phone();
  for (const invalid of [
    ...['', '한글', '\n', '\r', '\t', '\ud800', '\u0000', '\u202e', 'Back'].map(character),
    {...character('!'), key:'Space'}, {...back, key:'Enter'}, press('Cmd+Tab'), press('Ctrl+Shift+Tab'),
  ]) {
    assert.deepEqual(await run(invalid, back), ['failed', 'skipped']);
    await frame();
  }
  assert.deepEqual(sent, []);
  await stream.stop();
});

test('navigation consumes a fresh picture and never authorizes typing in the destination', async () => {
  const {sent, frame, stream, run} = await phone();
  for (const [command, expected] of [
    [back, 'Back'], [press('Shift+Tab'), 'shift+Tab'], [press('Page_Up'), 'PageUp'], [press('PageDown'), 'PageDown'],
  ]) {
    assert.deepEqual(await run(command, character('!')), ['succeeded', 'skipped']);
    assert.equal(sent.at(-1).method, 'press_key');
    assert.equal(sent.at(-1).key, expected);
    await frame();
    assert.deepEqual(await run(press('cmd+a'), command), ['succeeded', 'skipped']);
    await frame();
  }
  assert.deepEqual(await run({type:'computer.hold', key:'Shift'}, press('Tab'),
    {type:'computer.release', key:'Shift'}, character('!')), ['succeeded', 'succeeded', 'succeeded', 'skipped']);
  assert.equal(sent.at(-1).key, 'shift+Tab');
  await stream.stop();
});

test('a refused navigation or IME action is not retried through a fallback', async () => {
  for (const command of [press('Shift+Tab'), character('가'), back]) {
    const {sent, stream, run} = await phone(() => false);
    assert.deepEqual(await run(command, press('Enter')), ['skipped', 'skipped']);
    assert.equal(sent.length, 1);
    await stream.stop();
  }
});

test('the embedded edit queue serializes dispatch without Promise.withResolvers', async () => {
  const source = readFileSync(new URL('../kernel/runtime/skydive/commands.mjs', import.meta.url), 'utf8');
  const makeQueue = runInNewContext('Promise.withResolvers = undefined;\n' +
    source.replace(/^export /gm, '') + '\ncommandEvents');
  const order = [];
  let release;
  const wait = new Promise(resolve => { release = resolve; });
  const queue = makeQueue(async command => {
    order.push(command.key);
    if (command.key === 'Home') await wait;
    return {};
  }, () => {}, () => {}, undefined, () => undefined);
  const send = (batch_seq, key) => queue.receive({type:'computer.commands', batch_seq, updates:[
    {op:'ready', command_id:key, command:press(key), input_video_capture_ntp_ms:1},
  ]});
  const first = send(1, 'Home');
  const second = send(2, 'End');
  assert.deepEqual(order, ['Home']);
  release();
  await Promise.all([first, second]);
  assert.deepEqual(order, ['Home', 'End']);
});
