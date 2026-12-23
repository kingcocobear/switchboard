"""Runs Switchboard on an emulated phone: opens it, then sets, rings, snoozes and stops a real alarm."""
import json, os, subprocess, sys, time, urllib.request
import websocket

PKG = "org.switchboard.launcher"
os.makedirs("shots", exist_ok=True)
failed = []


def adb(*a):
    return subprocess.run(["adb", *a], capture_output=True, text=True, timeout=90).stdout


def sh(cmd):
    return adb("shell", cmd)


def check(name, ok, extra=""):
    print(("PASS " if ok else "FAIL ") + name + ("" if ok else "  " + str(extra)[:600]), flush=True)
    if not ok:
        failed.append(name)


def shot(name):
    with open(f"shots/{name}.png", "wb") as f:
        subprocess.run(["adb", "exec-out", "screencap", "-p"], stdout=f, timeout=60)


def wait(fn, secs):
    end = time.time() + secs
    while time.time() < end:
        try:
            v = fn()
            if v:
                return v
        except Exception:
            pass
        time.sleep(2)
    return None


def pages():
    pid = sh(f"pidof {PKG}").strip()
    adb("forward", "tcp:9222", f"localabstract:webview_devtools_remote_{pid}")
    return json.load(urllib.request.urlopen("http://127.0.0.1:9222/json", timeout=10))


def js(code, page=None):
    ws = websocket.create_connection((page or pages()[0])["webSocketDebuggerUrl"], timeout=30, suppress_origin=True)
    try:
        ws.send(json.dumps({"id": 1, "method": "Runtime.evaluate",
                            "params": {"expression": code, "awaitPromise": True, "returnByValue": True, "userGesture": True}}))
        while True:
            m = json.loads(ws.recv())
            if m.get("id") == 1:
                r = m["result"]
                return r["result"].get("value") if "exceptionDetails" not in r else "ERROR " + json.dumps(r)[:500]
    finally:
        ws.close()


def alarm_page():   # the lock screen window is the page that has Alarm and not Native
    for p in pages():
        if js("typeof Alarm", p) == "object":
            return p


def ringing():
    return "RingService" in sh(f"dumpsys activity services {PKG}/.RingService") and "isForeground=true" in sh(f"dumpsys activity services {PKG}/.RingService")


def set_alarm():
    now = int(sh("date +%s"))
    when = sh(f"date -d @{now + 75} +%H:%M").strip()
    js("document.getElementById('wakeset').textContent==='Turn it off'&&document.getElementById('wakeset').click()")
    js(f"document.getElementById('waket').value='{when}';document.getElementById('wakeset').click()")
    time.sleep(2)
    return when, js("document.getElementById('wakenote').textContent")


apk = "app/build/outputs/apk/debug/app-debug.apk"
adb("install", "-r", apk)
sh(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
sh("locksettings set-disabled false")
adb("logcat", "-c")
sh(f"am start -n {PKG}/.MainActivity")
check("app opens", wait(lambda: js("document.getElementById('home')?1:0"), 60), adb("logcat", "-d", "-t", "80"))
if js("!!window.tooOld"):   # this emulated phone's web engine is from 2020 and can't be updated here
    check("an old web engine gets an explanation", js("getComputedStyle(document.getElementById('old')).display") == "block")
    shot("old-webview")
    js("document.getElementById('oldhome').click()")
    check("settings can be reached", wait(lambda: "settings" in sh("dumpsys activity activities | grep ResumedActivity").lower(), 15))
    sys.exit(f"{len(failed)} failed: {failed}" if failed else 0)

# A finger tap on the first button, then every screen: each must really be visible, not just open.
SEEN = """(()=>{const v=[...document.querySelectorAll('.view')].find(s=>!s.hidden);let n=0,h=0;
for(const y of [.1,.3,.5,.7,.95])for(const x of [.1,.5,.9]){n++;const e=document.elementFromPoint(innerWidth*x,innerHeight*y);if(e&&v.contains(e))h++}
return v.id+' '+h+'/'+n})()"""
time.sleep(3)
spot = js("(()=>{const r=document.getElementById('askbar').getBoundingClientRect();return [(r.x+r.width/2)*devicePixelRatio,(r.y+r.height/2)*devicePixelRatio]})()")
inset = 128   # the emulated phone's status bar, above the page
sh(f"input tap {int(spot[0])} {int(spot[1]) + inset}")
time.sleep(2)
shot("0-add-first-model")
check("tapping Add your first model shows the form", js(SEEN) == "edit 15/15", js(SEEN))
for v in js("[...document.querySelectorAll('.view')].map(s=>s.id)"):
    js(f"go('{v}')")
    time.sleep(.7)
    want = "home" if v == "world" else v   # with no AI yet there is nobody to visit, so it goes home
    check(f"screen '{v}' is visible", js(SEEN) == f"{want} 15/15", js(SEEN))
    shot("screen-" + v)
js("goHome()")

feed = js("""new Promise(r=>{const old=window.onFeed;window.onFeed=(i,ok,t)=>{window.onFeed=old;r([ok,t.slice(0,300)])};
Native.feed('t','https://news.google.com/rss/search?q=%22Springfield%22%20Illinois&hl=en-US&gl=US&ceid=US:en');setTimeout(()=>r([false,'timed out']),30000)})""")
check("a real news feed can be read", feed[0] and "<rss" in feed[1], feed)

seed = {"models": [{"id": "z", "name": "Buddy", "kind": "phone", "base": "http://127.0.0.1:1/v1", "model": "m"}], "cur": "z",
        "off": [], "turns": [], "looks": {"z": {"form": "wolf", "color": "#7f8da6", "inner": "#eef1f6", "size": 90, "x": 50, "y": 50}}}
js(f"localStorage.setItem('switchboard',{json.dumps(json.dumps(seed))});location.reload()")
time.sleep(5)
shot("1-home")
check("character shows", js("document.querySelectorAll('#orb .hd').length") == 1)
check("apps load", wait(lambda: js("document.querySelectorAll('#favs .ic').length") > 0, 30))
check("fonts and pictures can be saved", js("""new Promise(r=>{const q=indexedDB.open('test',1);q.onupgradeneeded=()=>q.result.createObjectStore('f');
q.onsuccess=()=>{const t=q.result.transaction('f','readwrite');t.objectStore('f').put(new ArrayBuffer(9),'a');t.oncomplete=()=>r('ok');t.onerror=()=>r('no')};q.onerror=()=>r('no')})""") == "ok")
js("document.getElementById('picfiles').click()")
top = lambda: sh("dumpsys activity activities | grep -E 'topResumedActivity|ResumedActivity'")
check("picture picker opens", wait(lambda: "documentsui" in top().lower(), 20), top())
shot("2-picker")
sh("input keyevent 4")
time.sleep(3)
js("jackIn()")
time.sleep(3)
check("jacking in shows the full body", js("[document.querySelectorAll('#hero .l1,#hero .l2,#hero .a1,#hero .a2').length,document.getElementById('hero').getBoundingClientRect().height>150]") == [4, True])
check("the whole world is visible", js(SEEN) == "world 15/15", js(SEEN))
shot("5-inside")
js("""(()=>{const a=document.getElementById('arena'),r=a.getBoundingClientRect();a.dispatchEvent(new MouseEvent('click',{clientX:r.right-60,clientY:r.bottom-20,bubbles:true}))})()""")
time.sleep(3)
moved = js("(()=>{const h=document.getElementById('hero').getBoundingClientRect(),a=document.getElementById('arena').getBoundingClientRect();return h.x+h.width/2-a.x-a.width/2})()")
check("it walks to where you tap", (moved or 0) > 40, moved)
js("feel('thinking')")
time.sleep(1)
check("it powers up while thinking", js("getComputedStyle(document.querySelector('#hero .au')).display") != "none")
shot("6-power")
js("feel('idle')")
box = js("""(()=>{const w=innerWidth;return [...document.querySelectorAll('#hero .tl,#hero .a1,#hero .a2')].every(e=>{const r=e.getBoundingClientRect();return r.left>=-6&&r.right<=w+6})})()""")
check("nothing hangs off the edge when it walks to the side", box)
js("document.getElementById('arena').dispatchEvent(new MouseEvent('click',{clientX:innerWidth/2,clientY:500,bubbles:true}));startGame(20)")
time.sleep(5)
shot("7-game")
spot = js("(()=>{const b=document.querySelector('.bug');if(!b)return null;const r=b.getBoundingClientRect();return [(r.x+32)*devicePixelRatio,(r.y+32)*devicePixelRatio]})()")
check("bugs show up", bool(spot))
for _ in range(12):   # tap like a person would, wherever a bug is right now
    at = js("(()=>{const b=[...document.querySelectorAll('.bug')].map(b=>b.getBoundingClientRect()).find(r=>r.x>0&&r.right<innerWidth&&r.y>0);return b?[(b.x+32)*devicePixelRatio,(b.y+32)*devicePixelRatio]:null})()")
    if at:
        sh(f"input tap {int(at[0])} {int(at[1]) + inset}")
check("tapping bugs scores", wait(lambda: js("parseInt(document.getElementById('gscore').textContent)") > 0, 5))
check("the round ends by itself", wait(lambda: js("!document.getElementById('world').classList.contains('game')&&/bugs? for/.test(document.getElementById('wtalk').textContent)"), 60), js("document.getElementById('wtalk').textContent"))
shot("8-result")
js("goHome()")

# Models that never answer must not hold anything else up, and must let go when told to.
import socket
hang = socket.create_server(("0.0.0.0", 8799), backlog=16)
js("""window.__r={};var or=onReply;window.onReply=(i,s,t)=>{window.__r[i]=s;or(i,s,t)};
for(let i=0;i<6;i++)Native.request('h'+i,JSON.stringify({id:'',api:'openai',url:'http://10.0.2.2:8799/v1/x',key:'',wait:i?300:4}),'{}')""")
check("a silent model times out", wait(lambda: js("window.__r.h0") == 408, 15), js("window.__r"))
fast = js("""new Promise(r=>{const old=window.onFeed,t=Date.now();window.onFeed=(i,ok)=>{window.onFeed=old;r(ok)};
Native.feed('t2','https://news.google.com/rss/search?q=fair&hl=en-US&gl=US&ceid=US:en');setTimeout(()=>r(false),20000)})""")
check("news still loads while models hang", fast)
js("for(let i=1;i<6;i++)Native.cancel('h'+i)")
check("cancelled questions let go", wait(lambda: js("Object.keys(window.__r).length") == 6, 15), js("window.__r"))
hang.close()
js("openAsk();goHome()")

# Holding the home button: Switchboard as the assistant, asked about the Settings app.
speech = sh("settings get secure voice_recognition_service").strip()
sh(f"cmd role add-role-holder android.app.role.ASSISTANT {PKG}")
time.sleep(3)
check("can be chosen as the assistant", js("Native.isAssistant()"), sh("settings get secure assistant; settings get secure voice_interaction_service"))
print("INFO speech service before:", speech, "after:", sh("settings get secure voice_recognition_service").strip(), flush=True)
sh("am start -a android.settings.SETTINGS")
time.sleep(4)
sh("input keyevent 219")
check("holding home brings the screen into the chat", wait(lambda: js("!document.getElementById('shot').hidden"), 20), top())
time.sleep(1)
shot("4-screen")
seen = js("[document.querySelector('#shot img')?.naturalWidth||0, document.getElementById('shot').textContent]")
check("picture of the screen arrived", seen and seen[0] > 100, seen)
check("names the app", seen and "Settings" in seen[1], seen)
check("chat is in front", "MainActivity" in top(), top())
js("[...document.querySelectorAll('#shot button')].find(b=>/Back to/.test(b.textContent)).click()")
check("back to the app works", wait(lambda: "settings" in top().lower(), 10), top())
sh(f"am start -n {PKG}/.MainActivity")
time.sleep(2)
js("document.getElementById('fresh').click();goHome()")

# An event alert, with the app in the background.
js("Native.planAlerts(JSON.stringify([{at:Date.now()+20000,title:'Tomorrow around town',text:'Test car show at 10 AM'}]))")
sh("am start -a android.settings.SETTINGS")
check("event alert arrives", wait(lambda: "Tomorrow around town" in sh("dumpsys notification --noredact"), 100))
sh(f"am start -n {PKG}/.MainActivity -a {PKG}.NEWS")
check("alert opens Around town", wait(lambda: js("!document.getElementById('news').hidden"), 10))
js("window.__v=null;var o=onSpoken;window.onSpoken=t=>{window.__v=t;o(t)};Native.speak('Hello from Switchboard',1)")
print("INFO voice result:", wait(lambda: (lambda v: None if v is None else repr(v))(js("window.__v")), 25), flush=True)
js("goHome()")

when, note = set_alarm()
check("alarm is set", str(note).startswith("Set"), note)
check("Android has it scheduled", PKG in sh("dumpsys alarm | grep -A3 'Next alarm clock'") or PKG in sh("dumpsys alarm | grep RTC_WAKEUP"))
sh(f"am start -a android.settings.SETTINGS")
time.sleep(2)
sh("input keyevent 223")   # screen off, which also locks it
check("alarm rings with the phone locked", wait(ringing, 170), sh(f"dumpsys activity services {PKG}"))
time.sleep(5)
shot("3-ringing")
check("screen turned on", "mWakefulness=Awake" in sh("dumpsys power | grep mWakefulness"))
check("character is on the lock screen", "WakeActivity" in top(), top())
p = wait(alarm_page, 20)
check("alarm page loads", p)
if p:
    check("lock screen page cannot reach apps or keys", js("typeof Native", p) == "undefined")
    check("lock screen shows only the alarm", js("getComputedStyle(document.querySelector('.app')).visibility", p) == "hidden")
    check("same character", js("document.querySelectorAll('#waker .hd').length", p) == 1)
    js("document.getElementById('snooze').click()", p)
check("snooze stops the ringing", wait(lambda: not ringing(), 15))
check("still locked after snooze", "WakeActivity" not in top() and "MainActivity" not in top(), top())
check("snooze is scheduled", PKG in sh("dumpsys alarm | grep RTC_WAKEUP"))

sh("input keyevent 224; wm dismiss-keyguard")
sh(f"am start -n {PKG}/.MainActivity")
time.sleep(4)
when, note = set_alarm()
sh("am force-stop com.android.settings; input keyevent 223")
check("rings a second time", wait(ringing, 170))
time.sleep(4)
p = wait(alarm_page, 20)
if p:
    js("document.getElementById('up').click()", p)
check("I'm up stops it", p and wait(lambda: not ringing(), 15))
log = adb("logcat", "-d", "-b", "crash")
check("no crashes", PKG not in log, log[-1500:])
sys.exit(f"{len(failed)} failed: {failed}" if failed else 0)
