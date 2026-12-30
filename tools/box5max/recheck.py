"""Replay the affected MPV workload and isolate codec changes using a second AVD."""
import sys,anr,layer,ops,run as L,station
if __name__=='__main__':
 variant=sys.argv[1]
 if variant=='mpv264':station.MEDIA[:]=['v264.mp4']*3
 try:ops.main('mpv',int(sys.argv[2]))
 finally:
  L.report['variant']=variant
  L.report['anr_diagnostic']=anr.diagnose()
  if L.report['anr_diagnostic']['events']:L.report['flags'].append('anr_event')
  layer.finish()
 if L.report['flags']:raise SystemExit(2)
