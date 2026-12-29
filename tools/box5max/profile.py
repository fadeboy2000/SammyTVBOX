"""Optional read-only ADB sample. No package data, logs, unique identifiers or serials written."""
import re,sys,subprocess,time,json,statistics
P='com.fongmi.android.tv'
def read(cmd):
 p=subprocess.run(['adb','shell',cmd],timeout=15,capture_output=True,text=True)
 if p.returncode:raise RuntimeError('ADB unavailable or read denied')
 return p.stdout.strip()
def number(s,rx):
 m=re.search(rx,s)
 return int(m[1]) if m else None
def group(s):
 return {k:number(s,k+r':\s+(\d+)') for k in ('MemTotal','MemAvailable','SwapTotal','SwapFree')}
def sample():
 r={'system_kib':group(read('cat /proc/meminfo'))}
 for suffix in ('',':site',':spider',':search'):
  pid=read('pidof '+P+suffix+' || true').split()
  if pid and pid[0].isdigit():
   s=read('dumpsys meminfo '+pid[0])
   r[suffix[1:] or 'main']={k:number(s,k+r':\s+(\d+)') for k in ['TOTAL PSS','Java Heap','Native Heap','Graphics']}
 return r
def main():
 result={'cores':read('cat /sys/devices/system/cpu/online'),'wm_size':read('wm size'),'build':{}}
 for k in ('ro.build.version.sdk','ro.build.version.release','ro.product.cpu.abilist','dalvik.vm.heapgrowthlimit','dalvik.vm.heapsize','ro.config.low_ram'):
  result['build'][k]=read('getprop '+k)
 result['cpu_max_khz']=[int(n) for n in read('cat /sys/devices/system/cpu/cpu*/cpufreq/cpuinfo_max_freq 2>/dev/null || true').split() if n.isdigit()]
 result['samples']=[]
 for i in range(12):
  if i:time.sleep(5)
  result['samples'].append(sample())
 print(json.dumps(result,indent=2))
if __name__=='__main__':main()
