// Embedded host. Media and signaling stay in Android. Only frame metadata and
// validated desktop commands cross this boundary. All messages are JSON values.
const pending = new Map(), alarms = new Map();
let serial = 0, stream, session, picture;
function setTimeout(callback, ms) {
  const id = ++serial;
  alarms.set(id, callback);
  alarm(id, ms);
  return {id, unref() {}};
}
function clearTimeout(timer) {
  if (timer && alarms.delete(timer.id)) cancelAlarm(timer.id);
}
class AbortController {
  signal = {aborted:false};
  abort() {
    this.signal.aborted = true;
    this.signal.cancel?.();
  }
}
const timers = {setTimeout(ms, _, {signal}) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(resolve, ms);
    signal.cancel = () => { clearTimeout(timer); reject(Error('Cancelled')); };
  });
}};
const Buffer = {byteLength: utf8Size};
const console = {error() {}};
// A stop ends one turn only in a live voice or explicitly repeating session.
// A hangup, transport error or missing input receipt never retries a submission.
let repeated, repeatTimer, automatic;
function setRepeat(text, id) {
  clearTimeout(repeatTimer);
  repeatTimer = undefined;
  repeated = id > 0 && text ? {text, id} : undefined;
}
const repeat = {
  get enabled() { return Boolean(repeated); },
  turnEnded() {
    if (!repeated || repeatTimer) return;
    const request = repeated;
    function attempt() {
      if (request !== repeated) return;
      if (!session.canRepeat || !stream.idle || !repeatAllowed(request.id)) {
        repeatTimer = setTimeout(attempt, 1000);
        return;
      }
      repeatTimer = undefined;
      automatic = session.append(request.text);
      automatic.then(() => { automatic = undefined; }, finish);
    }
    repeatTimer = setTimeout(attempt, 5000);
  }
};
function finish(error) {
  setRepeat();
  endCall(Boolean(error), error?.code === 'SKYDIVE_ACCESS', error?.code === 'SKYDIVE_LIMIT');
}
function call(_, {method, params}) {
  if (method === 'skydive_frame') return Promise.resolve(picture);
  if (method === 'skydive_key_frame' || method === 'skydive_stop') return Promise.resolve(true);
  if (method === 'skydive_open') return Promise.resolve({
    app:'phone', stream_id:randomUUID(), cursor:true, foreground:true, live_voice:voice, ink,
  });
  const id = ++serial;
  return new Promise(resolve => {
    // Labels, status updates and text annotations all reach the same banner.
    // Never retain an edit, a speculative preview or a refused display.
    const caption = method === 'skydive_label' || (method === 'skydive_ink' && typeof params.text === 'string');
    pending.set(id, caption ? shown => {
      if (shown === true) globalThis.recordAgentReply?.(params.text);
      resolve(shown);
    } : resolve);
    dispatch(id, method, JSON.stringify(params));
  });
}
let voice, ink;
async function start(config) {
  ink = config.ink === true;
  voice = config.task === '';
  setRepeat(config.task, config.repeatId);
  stream = await openSkydive('phone', call, undefined, {sessionId:randomUUID()}, finish, false, undefined,
    repeat, globalThis.recordPendingAction);
  session = typedSession({
    voice, instruction:voice ? undefined : config.task,
    send:event => sendMessage(JSON.stringify(event)), ready:activate, close:finish,
    redirect:stream.redirect, linkChanged:() => stream.redirect({forgetPictures:true}),
    commands:stream.receive, onLabel:stream.announce,
    prepareText:globalThis.prepareInputText, rememberText:globalThis.rememberInputText,
    recordResult:globalThis.recordActionResult,
  });
  session.answer({session:{id:config.id},transport:{type:'webrtc',sdp:'native'}});
}
async function receiveNative({type, value, id}) {
  if (type === 'start') return start(value);
  if (type === 'alarm') {
    const fn = alarms.get(id);
    alarms.delete(id);
    fn?.();
  } else if (type === 'reply') {
    const resolve = pending.get(id);
    pending.delete(id);
    resolve?.(value);
  } else if (type === 'frame') {
    picture = {...value, mimeType:'video/avc',data:true};
    await stream.next({video:true});
  } else if (type === 'event') {
    await session.receive(value);
  } else if (type === 'cancelRepeat') {
    setRepeat();
  } else if (type === 'append') {
    setRepeat();
    if (automatic) await automatic;
    setRepeat(value, id);
    await session.append(value);
    inputAccepted();
  } else if (type === 'interrupt') stream?.redirect({forgetPictures:true});
}
globalThis.pump = () => { receiveNative(JSON.parse(takeMessage())).catch(finish); };
