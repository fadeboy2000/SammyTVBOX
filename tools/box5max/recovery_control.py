"""4 GB disposable AVD, self-hosted HLS only. Counterbalanced recovery control."""
import sys,time
import layer,station,run as L,ui,stackcheck,anr
from faults import Origin

def order():
    for i in range(4):
        for f in (('offline','503') if i%2==0 else ('503','offline')):
            first=(i in (0,3)) == (f=='offline')
            for trigger in (first,not first):
                yield f,trigger

def experiment():
    station.Lab=Origin
    layer.start(4096,'waitControl',10)
    pid=L.sh('pidof '+L.pkg)
    L.report['rounds']=rows=[]
    flags=L.report['flags']
    for i,(fault,play) in enumerate(order()):
        row=dict(i=i,case=fault,play=play,initial=L.focus())
        rows.append(row)
        pre=Origin.hits.copy()
        t=time.monotonic()
        def at(delay):
            time.sleep(max(0,t+delay-time.monotonic()))
        def check(key):
            row[key+'_s']=round(time.monotonic()-t,2)
            row[key]=L.visual(str(i)+'_'+key)['pattern_motion']
            row[key+'_ok_requests']=Origin.hits['normal']-pre['normal']
        Origin.fault=fault
        L.send(station.ROOT+'/trial'+str(200+i)+'/index.m3u8')
        at(10);check('initial_motion')
        at(29);check('during')
        at(36);Origin.fault='normal'
        row['fault_attempts']=Origin.hits[fault]-pre[fault]
        row['restored_s']=round(time.monotonic()-t,2)
        at(46);check('auto10')
        at(58);check('auto22')
        at(63)
        row['foreground']=L.focus()
        row['action_s']=round(time.monotonic()-t,2)
        row['key_sent']=bool(play and not row['auto22'] and row['foreground']=='VideoActivity')
        if row['key_sent']:L.key(126)
        at(71);check('after35')
        at(82);check('after46')
        row['video_count']=stackcheck.snapshot()['video']
        if not row['fault_attempts'] or row['during'] or row['initial_motion']:flags.append('injection_'+str(i))
        if not row['auto22']:flags.append('no_auto22_'+str(i))
        if not row['after46'] or not row['after46_ok_requests']:flags.append('no_final_'+str(i))
        if not pid or pid!=L.sh('pidof '+L.pkg):
            flags.append('pid_change')
            break
        ui.home()
        L.save()
        at(94)
    L.report['complete']=len(rows)==16 and 'pid_change' not in flags

if __name__=='__main__':
    try:experiment()
    finally:
        Origin.fault='normal'
        L.report['anr_diagnostic']=anr.diagnose()
        layer.finish()
    if L.report['flags'] or L.report['anr_diagnostic']['events']:raise SystemExit(2)
