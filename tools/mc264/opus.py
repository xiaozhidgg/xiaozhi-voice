from pathlib import Path
import hashlib,concurrent.futures,subprocess as sp,zipfile
b=Path(__file__).resolve().parent/'opus';b.mkdir(exist_ok=True)
def get(t):
 name='lwjgl-opus-3.4.3'+('-natives-'+t if t else '')+'.jar';url='https://repo.maven.apache.org/maven2/org/lwjgl/lwjgl-opus/3.4.3/'+name
 f=b/name
 sha=sp.check_output(['curl.exe','-fsSL','--retry','3',url+'.sha1']).decode().strip().split()[0]
 if not f.exists() or hashlib.sha1(f.read_bytes()).hexdigest()!=sha:sp.run(['curl.exe','-fsSL','--retry','3',url,'-o',f],check=True)
 assert hashlib.sha1(f.read_bytes()).hexdigest()==sha
 with zipfile.ZipFile(f) as z:print(name,f.stat().st_size,[(k,z.getinfo(k).file_size) for k in z.namelist() if k.endswith(('.so','.dll','.dylib'))])
with concurrent.futures.ThreadPoolExecutor(6) as ex:list(ex.map(get,['','windows','windows-arm64','linux','linux-arm64','macos','macos-arm64']))
