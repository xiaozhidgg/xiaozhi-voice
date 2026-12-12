from pathlib import Path
import json,subprocess as sp,hashlib,sys,concurrent.futures as cf
b=Path(__file__).resolve().parent/'mc';b.mkdir(exist_ok=True,parents=True);libs=b/'libs';libs.mkdir(exist_ok=True)
def get(url,p,sha=None):
 def valid():return p.is_file() and (not sha or hashlib.sha1(p.read_bytes()).hexdigest()==sha)
 if valid():return p
 t=p.with_suffix(p.suffix+'.part');t.unlink(missing_ok=True)
 for n in range(4):
  r=sp.run(['curl.exe','-fsSL','--connect-timeout','12','--max-time','120','--retry','2','-C','-','-o',str(t),url],capture_output=True)
  if r.returncode==0:
   if not sha or hashlib.sha1(t.read_bytes()).hexdigest()==sha:t.replace(p); return p
   t.unlink(missing_ok=True)
  elif r.returncode in [22,33]:t.unlink(missing_ok=True)
 raise RuntimeError((url,r.returncode,r.stderr[:170]))
manifest=json.loads(get('https://piston-meta.mojang.com/mc/game/version_manifest_v2.json',b/'versions.json').read_bytes());ver=next(x for x in manifest['versions'] if x['id']=='26.4' and x['type']=='release');v=json.loads(get(ver['url'],b/'26.4.json',ver['sha1']).read_bytes());print(ver,v['javaVersion'],v['downloads']['client'],flush=True)
a=[(v['downloads'][k],b/(k+'.jar')) for k in ['client','server']]
for lib in v['libraries']:
 art=lib['downloads'].get('artifact');name=lib['name']
 if art and 'natives-' not in name:a.append((art,libs/Path(art['path']).name))
print(len(a),[p.name for _,p in a if 'lwjgl-' in p.name],flush=True)
def fetch(row):
 art,p=row
 try:get(art['url'],p,art['sha1']);return True
 except Exception as e:print('FAILED',str(e),flush=True);return False
with cf.ThreadPoolExecutor(8) as ex:res=list(ex.map(fetch,a))
print('downloaded',sum(res),'of',len(res));sys.exit(not all(res))
