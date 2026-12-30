"""Bounded AVD-only diagnostics. No modification of application code or manifest."""
import sys,time,run as L,layer,station,stackcheck,diagnostics,anr,ui
def clear_top(url):
 L.sh('am start -W --activity-clear-top --activity-single-top -n '+L.pkg+'/.ui.activity.HomeActivity -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT '+url)
def select_site(alt,desired,round_num,labels):
 if desired in labels and round_num%2:
  return ui.act('pick'+station.NAMES[alt][desired]).get('acted')=='true'
 for _ in range(3):L.key(19);time.sleep(.2)
 for _ in range(desired):L.key(20);time.sleep(.3)
 L.key(23)
 return False
if __name__=='__main__':
 mode=sys.argv[1];ram=int(sys.argv[2])
 try:
  if mode=='remote':
   diagnostics.navigate(ram,stackcheck.seed_scores,select_site)
   L.report['case']=mode
  elif mode=='clearTop':
   L.send=clear_top
   stackcheck.repeated(mode,ram)
   if any(r['video']!=1 for r in L.report['rounds']):L.report['flags'].append('stack_check')
  else:raise RuntimeError('unsupported scenario')
 finally:
  L.report['anr_diagnostic']=anr.diagnose();layer.finish()
 if L.report['flags'] or L.report['anr_diagnostic']['events']:raise SystemExit(2)
