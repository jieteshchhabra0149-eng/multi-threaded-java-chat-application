/** Exercise the actual inline frontend script with deterministic STOMP + DOM doubles.
 * Run: node --test tests/room-switch.test.cjs
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');

const html = fs.readFileSync(process.env.NEXUS_TEMPLATE ||
  path.join(__dirname, '../src/main/resources/templates/index.html'), 'utf8');
const script = [...html.matchAll(/<script>([\s\S]*?)<\/script>/g)].at(-1)[1];

function fixture({autoConnect=true}={}) {
  const elements = new Map(), subscriptions = [], sends = [], renders = [], typers = [], timers = new Map();
  let timerId = 0;
  function el(id) {
    if (!elements.has(id)) {
      const object = {
        value: '', style: {}, className: '', textContent: '', children: [],
        classList: {add(){}, remove(){}, toggle(){}}, addEventListener(){},
        appendChild(child){this.children.push(child);}, remove(){},
        set innerHTML(value){ this.html = value; this.children = []; if(id==='messages') renders.length=0; },
        get innerHTML(){ return this.html; }
      };
      elements.set(id, object);
    }
    return elements.get(id);
  }
  let client;
  const clients=[];
  function createClient() {
    return {
      connected: false,
      connect(_, success, error){this.success=success; this.error=error;},
      subscribe(dest, callback){
        const sub={dest, callback, active:true, client:this, unsubscribe(){sub.active=false;}};
        subscriptions.push(sub); return sub;
      },
      send(dest, _, body){
        if(!this.connected) throw Error('send while disconnected');
        sends.push({dest, body:JSON.parse(body), client:this});
      }
    };
  }
  const sandbox = {
    document:{getElementById:el, addEventListener(){}, createElement(){ return el(Symbol()); }},
    SockJS:function(){},
    Stomp:{over(){ client=createClient(); clients.push(client); return client;}},
    fetch:async()=>({json:async()=>[]}),
    crypto:{randomUUID:()=> 'local-id'},
    console:{error(){}, log(){}},
    setTimeout(cb,ms){ const id=++timerId;timers.set(id,{cb,ms});return id;},
    clearTimeout(id){timers.delete(id);},
    setInterval(cb,ms){const id=++timerId;timers.set(id,{cb,ms,interval:true});return id;},
    clearInterval(id){timers.delete(id);}
  };
  vm.createContext(sandbox);
  vm.runInContext(script, sandbox);
  sandbox.record = (m, animate)=>renders.push([m.id,m.room,animate]);
  sandbox.recordTyping=(name)=>typers.push(name);
  vm.runInContext(`myUsername='learner'; rooms=[{id:'general',name:'General',description:'main'},{id:'tech',name:'Tech',description:'tech'},{id:'random',name:'Random',description:'random'}]; renderMessage=record; showTyping=recordTyping; ${autoConnect ? 'initWebSocket();' : ''}`,sandbox);
  function deliver(dest, payload, includeStale=false) {
    subscriptions.filter(s=>s.dest===dest && (includeStale || s.active) && s.client===client).forEach(s=>s.callback({body:JSON.stringify(payload)}));
  }
  function activate(){ client.connected=true; client.success({}); }
  return {
    el, subscriptions, sends, renders, typers, timers, clients,
    get client(){return client;},
    activate, deliver,
    run:code=>vm.runInContext(code,sandbox),
    history:rows=>deliver('/user/queue/history',rows),
    active:()=>subscriptions.filter(s=>s.active && s.client===client).map(s=>s.dest).sort(),
    joinSends:()=>sends.filter(s=>s.dest==='/app/chat.join').map(s=>s.body.roomId),
    msgSends:()=>sends.filter(s=>s.dest==='/app/chat.send')
  };
}
function message(id,room,type='CHAT'){return {id,room,type,sender:'friend',content:id,timestamp:new Date().toISOString()};}

test('room switch unsubscribes messages and typing, and ignores an old callback',()=>{
  const f=fixture();f.activate();f.history([]);
  const old=f.subscriptions.find(s=>s.dest==='/topic/room/general');
  f.run("joinRoom('tech')");f.history([]);
  assert.deepEqual(f.active(), ['/topic/room/tech','/topic/room/tech/typing','/user/queue/history'].sort());
  old.callback({body:JSON.stringify(message('stale','general'))});
  f.deliver('/topic/room/tech',message('new','tech'));
  f.deliver('/topic/room/general/typing',message('t1','general','TYPING'),true);
  f.deliver('/topic/room/tech/typing',message('t2','tech','TYPING'));
  assert.deepEqual(f.renders,[['new','tech',true]]);
  assert.deepEqual(f.typers,['friend']);
});

test('rapid switching requests only one join until its history acknowledgement, then latest desired room',()=>{
  const f=fixture();f.activate();f.history([]);
  f.run("joinRoom('tech');joinRoom('random')");
  assert.deepEqual(f.joinSends(),['tech']);
  f.history([message('old','tech')]);
  assert.deepEqual(f.joinSends(),['tech','random']);
  f.history([message('wanted','random')]);
  assert.deepEqual(f.renders,[['wanted','random',false]]);
});

test('before connection and during pending join keep draft unsent; after matching history send correct room',()=>{
  const f=fixture();
  assert.doesNotThrow(()=>f.run("joinRoom('tech')"));
  f.activate();
  f.el('message-input').value='saved draft';
  f.run("sendMessage();handleTyping()");
  assert.equal(f.msgSends().length,0);
  assert.equal(f.sends.filter(s=>s.dest==='/app/chat.typing').length,0);
  assert.equal(f.el('message-input').value,'saved draft');
  f.history([]); // registration completes in general, then desired tech join
  assert.deepEqual(f.joinSends(),['tech']);
  f.run("sendMessage()");assert.equal(f.msgSends().length,0);
  f.history([]);
  f.run("sendMessage()");assert.equal(f.msgSends().length,1);
  assert.equal(f.msgSends()[0].body.room,'tech');
});

test('history arrives after live overlap: chronological snapshot followed by unique queued live message',()=>{
  const f=fixture();f.activate();f.history([]);
  f.run("joinRoom('tech')");
  f.deliver('/topic/room/tech',message('overlap','tech'));
  f.deliver('/topic/room/tech',message('later','tech'));
  f.history([message('older','tech'),message('overlap','tech')]);
  f.deliver('/topic/room/tech',message('overlap','tech'));
  assert.deepEqual(f.renders,[['older','tech',false],['overlap','tech',false],['later','tech',true]]);
});

test('revisiting room ignores stale subscription callback even with same room ID',()=>{
  const f=fixture();f.activate();f.history([]);
  const old=f.subscriptions.find(s=>s.dest==='/topic/room/general');
  f.run("joinRoom('tech')");f.history([]);
  f.run("joinRoom('general')");f.history([]);
  old.callback({body:JSON.stringify(message('old-general','general'))});
  f.deliver('/topic/room/general',message('fresh-general','general'));
  assert.deepEqual(f.renders,[['fresh-general','general',true]]);
});

test('lost acknowledgement reconnects to desired room, rejects callbacks from previous socket, and preserves drafts',()=>{
  const f=fixture();f.activate();f.history([]);
  f.run("joinRoom('tech')");f.el('message-input').value='persist';
  assert.equal(f.el('send-btn').disabled,true);
  const previousHistory=f.subscriptions.find(s=>s.dest==='/user/queue/history');
  const timeout=[...f.timers.values()].find(t=>t.ms===10000);
  assert.ok(timeout);timeout.cb();
  assert.equal(f.el('send-btn').disabled,true);
  const reconnect=[...f.timers.values()].find(t=>t.ms===3000);
  assert.ok(reconnect);reconnect.cb();f.activate();
  previousHistory.callback({body:JSON.stringify([message('old','tech')])});
  assert.equal(f.joinSends().length,1); // old history must not acknowledge new socket
  f.history([]);
  assert.deepEqual(f.joinSends(),['tech','tech']);
  assert.equal(f.el('send-btn').disabled,true);
  f.history([message('restored','tech')]);
  assert.equal(f.el('send-btn').disabled,false);
  assert.equal(f.el('message-input').value,'persist');
  assert.deepEqual(f.renders,[['restored','tech',false]]);
  assert.equal([...f.timers.values()].filter(t=>t.interval).length,1);
});

test('returning to general while registration is in flight waits for initial ack, no unnecessary join',()=>{
  const f=fixture();f.activate();
  f.run("joinRoom('tech');joinRoom('general')");
  assert.deepEqual(f.joinSends(),[]);
  f.history([message('registered','general')]);
  assert.deepEqual(f.joinSends(),[]);
  assert.deepEqual(f.renders,[['registered','general',false]]);
  assert.equal(f.el('send-btn').disabled,false);
});

// The login overlay remains clickable during its 400ms fade. Exercise the real entry point
// twice before the API room-list requests complete (e.g. Enter followed by a click).
test('rapid duplicate login creates exactly one STOMP socket and preserves the accepted name', async()=>{
  const f=fixture({autoConnect:false});
  f.el('username-input').value='Alice';
  f.run('connectChat()');
  assert.equal(f.el('username-input').disabled,true);
  assert.equal(f.el('login-submit').disabled,true);
  f.el('username-input').value='Bob';
  f.run('connectChat()');
  await new Promise(resolve=>setImmediate(resolve));
  assert.equal(f.clients.length,1,'only one socket can be created by the login overlay');
  f.activate();f.history([]);
  assert.equal(f.sends.find(s=>s.dest==='/app/chat.register').body.username,'Alice');
});

test('blank username does not consume the one login attempt', async()=>{
  const f=fixture({autoConnect:false});
  f.el('username-input').value='  ';
  f.run('connectChat()');
  await new Promise(resolve=>setImmediate(resolve));
  assert.equal(f.clients.length,0);
  f.el('username-input').value='Alice';
  f.run('connectChat()');
  await new Promise(resolve=>setImmediate(resolve));
  assert.equal(f.clients.length,1);
});
