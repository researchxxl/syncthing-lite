import subprocess as sp, xml.etree.ElementTree as ET, secrets, copy, pathlib, os,sys
from pathlib import Path
os.umask(0o077)
base=Path('private').absolute()
def generate(name):
 d=base/name
 if not (d/'config.xml').exists():
  sp.run(['syncthing','generate','--home='+str(d),'--gui-user=local','--gui-password=-'],input=(secrets.token_hex(32)+'\n').encode(),check=True,stdout=sp.DEVNULL)
 return ET.parse(d/'config.xml').getroot()
def config(name,xml,peerlist,port,path,kind):
 r=copy.deepcopy(xml[name])
 own=r.find('device')
 for item in r.findall('folder')+r.findall('device')[1:]:r.remove(item)
 own.set('name','Test phone' if name=='phone' else name)
 r.find('gui/address').text='/data/user/0/net.syncthing.encrypted/files/gui.sock' if str(path).startswith('/data/') else '127.0.0.1:'+str(port)
 opt=r.find('options')
 opt.find('urAccepted').text='-1'
 opt.find('natEnabled').text='false'
 opt.find('localAnnounceEnabled').text='false'
 for x in opt.findall('listenAddress'):opt.remove(x)
 ET.SubElement(opt,'listenAddress').text='tcp://127.0.0.1:'+str(port+100)
 for key in ['globalAnnounceEnabled','relaysEnabled']:opt.find(key).text='false'
 f=copy.deepcopy(r.find('defaults/folder'))
 f.attrib.update(id='sample',label='Sample',path=str(path),type=kind,fsWatcherEnabled='false',ignorePerms='true')
 for x in f.findall('device'):f.remove(x)
 ET.SubElement(f,'device',id=own.get('id'))
 for peer,pw in peerlist:
  dev=copy.deepcopy(xml[peer].find('device'))
  dev.set('name',peer)
  dev.find('address').text='tcp://127.0.0.1:'+str({'hub':26401,'origin':26402,'phone':26403}[peer])
  if pw:dev.set('untrusted','true')
  r.append(dev)
  p=ET.SubElement(f,'device',id=dev.get('id'))
  if pw:ET.SubElement(p,'encryptionPassword').text=pw
 if name!='phone':
  second=copy.deepcopy(f)
  extra=base/name/'extra'
  (extra/'.stfolder').mkdir(parents=True,exist_ok=True)
  second.attrib.update(id='archive-02',label='Archive',path=str(extra))
  for pw in second.findall('device/encryptionPassword'):pw.text='another-fixture-password'
  if name=='origin':(extra/'sample.txt').write_text('second folder')
  r.insert(0,second)
 r.insert(0,f)
 ET.ElementTree(r).write(base/name/'config.xml')
if __name__=='__main__':
 x={n:generate(n) for n in ['hub','origin','phone']}
 for name,peers,port,kind in [('hub',[('origin',None),('phone',None)],26301,'receiveencrypted'),('origin',[('hub','fixture-pass')],26302,'sendonly'),('phone',[('hub','fixture-pass')],26303,'receiveonly')]:
  path=base/name/'stage'
  (path/'.stfolder').mkdir(parents=True,exist_ok=True)
  if name=='phone':(path/'.stignore').write_text('*\n')
  config(name,x,peers,port,path,kind)
