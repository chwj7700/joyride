import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {runInNewContext} from 'node:vm';
import {randomUUID} from 'node:crypto';
import {typedSession} from '../kernel/runtime/skydive/session.mjs';

const host = readFileSync(new URL('../kernel/runtime/skydive/peer.mjs', import.meta.url), 'utf8');
for (const task of ['', '캘린더 열어 줘']) {
  test('Android follow-up stays on the active ' + (task ? 'text' : 'voice') + ' session', async () => {
    let starts = 0, receipts = 0, redirects = 0;
    const sent = [];
    const receive = runInNewContext(host + '\nreceiveNative', {
      randomUUID, typedSession, utf8Size:Buffer.byteLength,
      activate:() => starts++, inputAccepted:() => receipts++,
      sendMessage:body => sent.push(JSON.parse(body)),
      openSkydive:async () => ({redirect:() => redirects++}),
      endCall:() => assert.fail('unexpected disconnect'),
    });
    const event = body => receive({type:'event', value:JSON.stringify(body)});
    const accept = () => event({type:'input.accepted', delivery:'inference_transport',
      client_event_id:sent.at(-1).event_id, submission_id:sent.at(-1).submission_id});
    await receive({type:'start', value:{id:'one', task}});
    await event({type:'session.created', session:{id:'one'}});
    if (task) await accept();
    for (const value of ['내일 일정도 알려 줘', '오후만 보여 줘']) {
      const submitted = receive({type:'append', value});
      assert.equal(sent.at(-1).type, 'input.text.append');
      assert.equal(sent.at(-1).text, value);
      assert.equal(receipts, redirects - 1);
      await accept();
      await submitted;
      assert.equal(receipts, redirects);
    }
    assert.equal(starts, 1);
    assert.equal(receipts, 2);
    assert.equal(sent.length, task ? 3 : 2);
  });
}
