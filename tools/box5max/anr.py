"""Local ANR classifier for the b201 lab AVD. Never exports raw reports or user input."""
import re
import run as L
PROCESSES={L.pkg+s:s[1:] or 'main' for s in ('',':site',':spider',':retry',':web')}
def thread(text):
 lines=text.splitlines()
 state=next((k for k in ('Blocked','Native','Waiting','TimedWaiting','Runnable','Sleeping') if k in lines[0].split()),'unknown')
 frames=[]
 for line in lines[1:]:
  m=re.search(r'^\s*at ((?:com\.fongmi\.|com\.github\.catvod\.|androidx?\.|java\.|kotlin\.|is\.xyz\.|org\.videolan\.|[a-z]\d?\.)[A-Za-z0-9_.$<>-]{1,150})\([A-Za-z0-9_.$ -]+(?::([0-9]+))?\)',line)
  if m:frames.append([m[1],int(m[2] or 0)])
 libs=sorted(set(re.findall(r'(?:/|!)(lib(?:mpv|mediandk|android_runtime|ffmpeg|art|c|binder|houdini|ndk_translation|avcodec|mediacodec|stagefright|EGL|GLESv2|player|android)\.so)\b',text)))
 return dict(state=state,frames=frames[:22],modules=libs,lock_wait='waiting to lock' in text or 'waiting on' in text,owner=L.num(text,r'held by thread (\d+)'))
def parse(raw):
 found=[]
 for s in re.split('----- pid ',raw):
  if not s.strip():continue
  p=re.search(r'(?m)^Cmd line: (\S+)',s)
  if not p or p[1] not in PROCESSES:continue
  chunks=re.split('(?m)(?=^")',s)
  main=next((a for a in chunks if a.startswith('"main"')),None)
  if not main:continue
  data=thread(main)
  owner=data['owner']
  item=dict(proc=PROCESSES[p[1]],main=data)
  if owner:
   holding=next((c for c in chunks if ' tid='+str(owner)+' ' in c.split('\n')[0]),None)
   if holding:item['holding']=thread(holding)
  found.append(item)
 return found
def diagnose():
 events=L.sh('logcat -b events -d -s am_anr:I')
 targets=[]
 for line in events.splitlines():
  name=next((v for k,v in PROCESSES.items() if ','+k+',' in line),None)
  if name:
   reason=next((k for k in ['Input dispatching timed out','Broadcast of Intent','executing service','ContentProvider','no focused window'] if k in line),'other')
   targets.append(dict(process=name,reason=reason,wait_ms=L.num(line,r'Waited (\d+)ms')))
 raw=L.adb('shell','for f in $(ls -t /data/anr/anr_* 2>/dev/null | head -n 3); do head -c 2097152 "$f"; done',timeout=35)
 return dict(at_s=L.now(),events=targets,threads=parse(raw)[:6])

