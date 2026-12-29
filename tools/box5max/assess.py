"""Conservative coverage gates. Exit 2 means incomplete evidence, not necessarily a product defect."""
import json,sys
def assess(r):
 tests={v['case']:v for v in r.get('trials',[])}
 def motion(case):return tests.get(case,{}).get('pattern_motion',False)
 mem=[row for row in r.get('samples',[]) if row.get('main',{}).get('pss_kib')]
 totals=[sum((v.get('pss_kib') or 0) for v in row.values() if isinstance(v,dict)) for row in mem]
 def high(field):return round(max([(x['main'].get(field) or 0) for x in mem]+[0])/1024,1) if mem else None
 missing=[]
 if not r.get('complete'):missing.append('unfinished')
 if not r.get('armv7'):missing.append('ABI')
 if not mem:missing.append('memory')
 req=r.get('requests',{})
 for n in ['v264.mp4','v265.mp4','index.m3u8']:
  if not req.get(n) or not motion('open_'+n):missing.append('initial_motion_'+n)
  if n.endswith('.mp4') and not (motion('view_'+n) and tests.get('view_'+n,{}).get('new_requests',0)>0):missing.append('view_dispatch_'+n)
 d=r.get('decoder',{})
 if not (d.get('tapped') and {d.get('before'),d.get('after')}=={'soft','hard'} and motion('after_decode')):
  missing.append('decoder_mode_change_and_motion')
 if not (r.get('mpv_label') and motion('after_engine_action')):missing.append('mpv_selection_and_motion')
 for mode in ['player','mpv']:
  v=r.get('operation',{}).get(mode,{})
  if not v.get('position_advanced'):missing.append(mode+'_no_verified_position')
  if v.get('begin')!=v.get('end'):missing.append(mode+'_partial_round')
  if v.get('empty_selection') or v.get('driver_error'):missing.append(mode+'_empty_or_driver_error')
  if v.get('exceptions') or v.get('issues'):missing.append(mode+'_flags')
 if not motion('resume_screen'):missing.append('standby_motion')
 if not motion('resume_home'):missing.append('resume_home_motion')
 reasons=r.get('exit_reason_counts',{})
 if any(r.get('main_log_counts',{}).values()):missing.append('log_signal_needs_attribution')
 if any(k in reasons for k in ('ANR','CRASH','CRASH_NATIVE','LOW_MEMORY')):missing.append('abnormal_exit')
 return {'missing_or_flagged':missing,'rows_with_main':len(mem),'guest_MiB':round((r.get('total_kib') or 0)/1024,1),
 'main_peak_MiB':high('pss_kib'),'main_native_peak_MiB':high('native_kib'),'main_java_peak_MiB':high('java_kib'),
 'sum_peak_MiB':round(max(totals)/1024,1) if totals else None,'min_available_MiB':round(min([i['avail_kib'] for i in r.get('samples',[]) if i.get('avail_kib')] or [0])/1024,1),
 'exclusions':['no proof of physical hardware codec','no independent verification of engine selection, public stream or audio','no assertion of app stability from workflow status']}
if __name__=='__main__':
 result=assess(json.load(open(sys.argv[1])))
 print(json.dumps(result,indent=2))
 if result['missing_or_flagged']:raise SystemExit(2)
