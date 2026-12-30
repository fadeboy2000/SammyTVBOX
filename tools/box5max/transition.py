"""Separate engine-label changes from time to visible motion; keep ANR diagnostics numeric."""
import sys,time,station,anr,ui,run as L,layer
def run(ram):
 layer.start(ram,'transition',6)
 assert 'Success' in L.adb('install','-r','probe.apk')
 L.report['events']=[];steps=L.report['rounds']=[]
 flags=L.report['flags']
 initial=L.sh('pidof '+L.pkg)
 L.send(station.ROOT+'/v264.mp4');time.sleep(9)
 if not L.visual('baseline')['pattern_motion']:flags.append('baseline')
 for i,op in enumerate(('mpv','decode','exo','decode')):
  if L.focus()!='VideoActivity' or L.sh('pidof '+L.pkg)!=initial:
   flags.append('process_or_foreground_lost');break
  before=ui.act('bar_'+op)
  t=time.monotonic()
  step={'op':op,'before':before,'samples':[]};steps.append(step)
  for offset in [6,18,36]:
   time.sleep(max(0,t+offset-time.monotonic()))
   item=L.visual(str(i)+'_'+str(offset))
   step['samples'].append([round(time.monotonic()-t,2),item['pattern_motion']])
  after=ui.act('bar');step['after']=after
  changed={before.get('dec'),after.get('dec')}=={'hard','soft'} if op=='decode' else after.get('eng')==op and before.get('eng')==('mpv' if op=='exo' else 'exo')
  if not changed or before.get('acted')!='true':flags.append('mode_unverified_'+str(i))
  if not all(x[1] for x in step['samples']):flags.append('motion_gap_'+str(i))
  d=anr.diagnose()
  if d['events'] or d['threads']:
   step['anr']=d;flags.append('check_anr_'+str(i));L.save();break
  L.save()
 L.report['complete']=len(steps)==4
if __name__=='__main__':
 try:run(int(sys.argv[2]))
 finally:
  L.report['anr_diagnostic']=anr.diagnose()
  layer.finish()
 if L.report['flags']:raise SystemExit(2)
