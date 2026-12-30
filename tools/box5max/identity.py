"""Disposable AVD only. Check active media using independent HLS paths and colour."""
from pathlib import Path
import re,time,collections,threading
import station,run as L,layer,anr,ui,stackcheck

class Identified(station.Lab):
    counts=collections.Counter()
    lock=threading.Lock()
    target=None
    faulty=None
    def do_GET(self):
        m=re.fullmatch(r'/s(\d+)/(old|new|fresh)/(index\.m3u8|seg\d{3}\.ts)', self.path.split('?')[0])
        if not m:return super().do_GET()
        tag=(int(m[1]),m[2])
        part=m[3]
        kind='segment' if part.endswith('.ts') else 'list'
        with self.lock:
            fault=self.faulty if tag==self.target and kind=='segment' else None
            if self.command=='GET':
                self.counts[tag,'blocked' if fault else kind]+=1
        if fault=='offline':
            self.close_connection=True
            return
        if fault=='503':return self.send_error(503)
        if tag[1]!='old':
            self.path='/'+part
            return super().do_GET()
        f=Path('gray')/part
        if not f.is_file():return self.send_error(404)
        b=f.read_bytes()
        self.send_response(200)
        self.send_header('Content-Length',str(len(b)))
        self.send_header('Content-Type','video/mp2t' if kind=='segment' else 'application/vnd.apple.mpegurl')
        self.end_headers()
        if self.command!='HEAD':
            try:self.wfile.write(b)
            except OSError:pass

def toggle(tag,fault):
    with Identified.lock:
        Identified.target=tag
        Identified.faulty=fault

def tally(i):
    with Identified.lock:
        c=Identified.counts.copy()
    return {s+'_'+k:c[(i,s),k] for s in ['old','new','fresh'] for k in ['list','blocked','segment']}

def run():
    station.Lab=Identified
    layer.start(4096,'identity',12)
    pid=L.sh('pidof '+L.pkg)
    flags=L.report['flags']
    L.report['rounds']=rows=[]
    order=[('offline',1,1),('503',0,0),('offline',0,1),('503',1,0),
           ('503',1,1),('offline',0,0),('503',0,1),('offline',1,0)]
    for i,(fault,single,play) in enumerate(order):
        row=dict(i=i,case=fault,single=single,play=play);rows.append(row)
        def send(name):L.send(station.ROOT+'/s'+str(i)+'/'+name+'/index.m3u8')
        def sample(k):
            row[k+'_s']=round(time.monotonic()-t,2)
            v=L.visual(str(i)+'_'+k)
            gray=(v['top']=='VideoActivity' and len(v['colour'])==3 and max(v['colour'])<.05 and min(v['delta'])>.18)
            row[k]='colour' if v['pattern_motion'] else 'gray' if gray else 'unconfirmed'
            row[k+'_requests']=tally(i)
        def at(x):time.sleep(max(0,t+x-time.monotonic()))
        t=time.monotonic()
        send('old');at(9);sample('seed')
        if row['seed']!='gray' or not row['seed_requests']['old_segment']:flags.append('seed_'+str(i))
        at(17)
        if single:L.key(4);time.sleep(.8)
        else:ui.home()
        row['pre_video']=stackcheck.snapshot()['video']
        t=time.monotonic()
        toggle((i,'new'),fault);send('new')
        at(10);sample('initial')
        at(29);sample('during')
        at(36);toggle(None,None)
        row['restored_s']=round(time.monotonic()-t,2)
        at(46);sample('auto10')
        at(58);sample('auto22')
        row['action_s']=round(time.monotonic()-t,2)
        row['key_sent']=bool(play and row['auto22']!='colour' and L.focus()=='VideoActivity')
        if row['key_sent']:L.key(126)
        at(68);sample('after32')
        at(82);sample('after46')
        row['video']=stackcheck.snapshot()['video']
        if not row['auto22_requests']['new_blocked']:flags.append('fault_unconfirmed_'+str(i))
        if row['auto22']!='colour':flags.append('no_auto22_'+str(i))
        if row['after46']!='colour' or not row['after46_requests']['new_segment']:flags.append('target_unconfirmed_'+str(i))
        ui.home()
        t=time.monotonic()
        send('fresh');at(9);sample('check')
        if row['check']!='colour' or not row['check_requests']['fresh_segment']:flags.append('positive_control_'+str(i))
        ui.home();L.save()
        if not pid or pid!=L.sh('pidof '+L.pkg):flags.append('pid_change');break
    L.report['complete']=len(rows)==8 and 'pid_change' not in flags

if __name__=='__main__':
    try:run()
    finally:
        toggle(None,None)
        L.report['anr_diagnostic']=anr.diagnose()
        layer.finish()
    if L.report['flags'] or L.report['anr_diagnostic']['events']:raise SystemExit(2)
