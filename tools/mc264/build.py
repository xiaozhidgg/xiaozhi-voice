"""Build Minecraft 26.4 loader jars using the unobfuscated Mojang API and JDK 25."""
from pathlib import Path
import os, re, shutil, subprocess as sp, sys, zipfile, json, hashlib
ROOT=Path(__file__).resolve().parents[2]
os.chdir(ROOT)
B=Path('build/port264')
MC=B/'mc'
OUT=B/'classes'
GEN=B/'generated'
OUT.mkdir(exist_ok=True,parents=True)
HOME=os.environ.get('JAVA25_HOME') or os.environ.get('JAVA_HOME')
JAVAC=str(Path(HOME)/'bin/javac') if HOME else 'javac'
if not sp.check_output([JAVAC,'-version'],text=True).startswith('javac 25'):
    sys.exit('Set JAVA25_HOME to JDK 25.')
VERSION=re.search(r'(?m)^mod_version=(\S+)',Path('gradle.properties').read_text(encoding='utf8')).group(1)
CP=[MC/'client.jar',MC/'libs/*',B/'opus/*',OUT]
def javac(name,files,out=OUT,cp=CP):
    out.mkdir(exist_ok=True,parents=True)
    arg=B/(name+'.list');arg.write_text('\n'.join('"'+f.as_posix()+'"' for f in files),encoding='utf8')
    log=B/(name+'.log')
    with log.open('wb') as f:
        res=sp.run([JAVAC,'-J-Duser.language=en','-J-Dfile.encoding=UTF-8','-proc:none','--release','25','-encoding','UTF-8','-Xmaxerrs','500','-cp',os.pathsep.join(map(str,cp)),'-d',out,'@'+str(arg)],stdout=f,stderr=sp.STDOUT)
    print(name,len(files),'sources',res.returncode,log,flush=True)
    if res.returncode: print(log.read_text(encoding='utf8',errors='replace')[:500]);sys.exit(res.returncode)

def core():
    files=[]
    for module in ('audio','common','protocol'):
        for f in Path(module+'/src/main/java').rglob('*.java'):
            if f.name=='RnnoiseNative.java':
                src=f.read_text(encoding='utf8');assert src.count('JNI.callPPPF')==2
                f=GEN/'RnnoiseNative.java';f.parent.mkdir(parents=True,exist_ok=True)
                f.write_text(src.replace('JNI.callPPPF','RnnoiseCall.process'),encoding='utf8')
            files.append(f)
    files+=list(Path('audio/src/26_4/java').rglob('*.java'))
    javac('core',files)

def adapt(name,s):
    # Only the 26.4 source set uses these substitutions. Keep the shared 1.x sources intact.
    for a,b in [('GuiGraphics','GuiGraphicsExtractor'),('ResourceLocation','Identifier'),('net.minecraft.Util','net.minecraft.util.Util'),
                ('.drawString(','.text('),('.drawCenteredString(','.centeredText('),('.renderOutline(','.outline('),
                ('.setFormatter(','.addFormatter('),('.getProfile().getName()', '.getProfile().name()'),('.getGameProfile().getName()', '.getGameProfile().name()'),
                ('.dimension().location()', '.dimension().identifier()'),('new ClickEvent(ClickEvent.Action.RUN_COMMAND, ', 'new ClickEvent.RunCommand('),
                ('.hasPermission(2)', '.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER)'),
                ('.hasPermissions(2)', '.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER)'),
                ('import org.lwjgl.glfw.GLFW;', ''),('GLFW.GLFW_KEY_', 'InputConstants.KEY_'),('InputConstants.Type.KEYSYM','InputConstants.Type.KEYBOARD'),
                ('"category.xiaozhi_voice"','VoiceHoldKeys.CATEGORY'),('private static final String CATEGORY =','private static final KeyMapping.Category CATEGORY ='),
                ('Screen.isCopy(key)','event.isCopy()'),('Screen.isCut(key)','event.isCut()'),('pose.pushPose()', 'pose.pushMatrix()'),('pose.popPose()','pose.popMatrix()'),
                ('pose.scale(pos.scale(), pos.scale(), 1)','pose.scale(pos.scale(), pos.scale())'),('pose.translate(b.x(), b.y(), 0)','pose.translate(b.x(), b.y())')]:s=s.replace(a,b)
    s=re.sub(r'new HoverEvent\(\s*HoverEvent.Action.SHOW_TEXT,\s*','new HoverEvent.ShowText(',s)
    s=re.sub(r'addRenderableOnly\(\(gui,[^)]+\)\s*->','addRenderableOnly(gui ->',s)
    s=re.sub(r'keyPressed\(int key,[^)]+\)','keyPressed(net.minecraft.client.input.KeyEvent event)',s)
    s=re.sub(r'super.keyPressed\(key,[^)]+\)','super.keyPressed(event)',s)
    s=re.sub(r'(\w+(?:\.\w+)*).displayClientMessage\(([^\n]+), true\);',r'\1.sendOverlayMessage(\2);',s)
    if name=='VoiceSkin':
        s=s.replace('import com.mojang.blaze3d.systems.RenderSystem;','import net.minecraft.client.gui.GuiPipeline;')
        s=s[:s.index('        float[] previous')] + '''        int tint = (Math.round(opacity * 255) << 24) | 0xFFFFFF;
        gui.blit(GuiPipeline.TEXTURED,path,x,y,0f,0f,w,h,w,h,tint);
''' +s[s.index('        return true;'):]
        sig='public void renderWidget(GuiGraphicsExtractor gui,int mouseX,int mouseY,float partial)'
        s=s.replace(sig,'protected void extractContents(GuiGraphicsExtractor gui)',1).replace(sig,'public void extractWidgetRenderState(GuiGraphicsExtractor gui)')
        s=s.replace('super.renderWidget(gui,mouseX,mouseY,partial); return;', 'extractDefaultSprite(gui);',1).replace('super.renderWidget(gui,mouseX,mouseY,partial);','super.extractWidgetRenderState(gui);')
    if name=='VoiceHoldKeys':
        s=s.replace('private static final Map<Integer, Integer> SCANCODES = new HashMap<>();','static final KeyMapping.Category CATEGORY = KeyMapping.Category.register(net.minecraft.resources.Identifier.fromNamespaceAndPath("xiaozhi-voice", "voice"));')
        s=s[:s.index('        long window')] + '''        return isDown(client, mapping, InputConstants::isKeyDown,
                button -> button >= 1 && button <= 8 && (org.lwjgl.sdl.SDLMouse.nSDL_GetMouseState(0L, 0L) & (1 << (button-1))) != 0);
    }

''' +s[s.index('    static boolean isDown'):]
        s=s[:s.index('            case KEYSYM')] + '''            case KEYBOARD -> value > 0 && keyboard.test(value);
            case MOUSE -> mouse.test(value);
''' +s[s.index('        };',s.index('            case KEYSYM')):]
        s=s[:s.index('    private static int findKeysym')]+'}\n'
    if name=='VoiceHudEditScreen':
        for fn,params,args in [('mouseClicked',',boolean doubleClick',',doubleClick'),('mouseDragged',',double deltaX,double deltaY',',deltaX,deltaY'),('mouseReleased','','')]:
            s=re.sub(fn+r'\(double x,double y,int key[^)]*\) \{',fn+'(net.minecraft.client.input.MouseButtonEvent event'+params+') {\n        double x=event.x(), y=event.y(); int key=event.isLeftMouse()?0:1;',s)
            s=re.sub('super.'+fn+r'\(x,y,key[^)]*\)','super.'+fn+'(event'+args+')',s)
    if name=='VoiceHud':
        s=s.replace(', Face face) {',') {\n        Face face=VoiceHudFaces::draw;')
        s=s.replace('if (mc.screen == null) VoiceCaptionHud.render(gui,voice);','if (mc.screen == null) { VoiceCaptionBubbles.render(gui,voice); VoiceCaptionHud.render(gui,voice); }')
        s=s.replace('gui.flush();','gui.nextStratum();').replace('pose.translate(0, 0, 400);','')
    s=s.replace('net.minecraft.commands.SharedSuggestionProvider','net.minecraft.commands.suggestions.SuggestionContext').replace('SharedSuggestionProvider.suggest','SuggestionContext.suggest')
    s=s.replace('player.getServer()', 'player.level().getServer()').replace('joined.getServer()', 'joined.level().getServer()')
    s=s.replace('isSingleplayerOwner(player.getGameProfile())','isSingleplayerOwner(new net.minecraft.server.players.NameAndId(player.getGameProfile()))')
    s=s.replace('profile.getId()', 'profile.id()').replace('profile.getName()', 'profile.name()').replace('getProfile().getId()', 'getProfile().id()')
    s=s.replace('extends Screen {','extends VoicePanelScreen {').replace('isHoveredOrFocused()', '(isHovered() || isFocused())')
    s=s.replace('.options.hideGui','.gui.hud.isHidden()').replace('.setScreen(','.gui.setScreen(')
    s=re.sub(r'\b(mc|client|minecraft)\.screen\b',r'\1.gui.screen()',s)
    if name=='VoiceCaptionHelpScreen':
        s=s[:s.index('        var client = minecraft;',s.index('private void openLink'))]+'        ConfirmLinkScreen.confirmLinkNow(this, java.net.URI.create(url), true);\n'+s[s.index('    }\n',s.index('}, url, true));')):]
    return s

def shared():
    files=[]
    for f in Path('common-mc/src/main/java').rglob('*.java'):
        if f.stem in ('VoiceCaptionBubbles','VoiceHudFaces'):continue
        t=GEN/f.name;t.write_text(adapt(f.stem,f.read_text(encoding='utf8')),encoding='utf8');files.append(t)
    files+=list(Path('common-mc/src/26_4/java').rglob('*.java'))
    javac('shared',files)

def prepare():
    # Keep all downloaded dependencies in the ignored build tree.
    src=Path(__file__).parent
    for path in ['mcdeps.py', 'opus.py']+[name+'/deps.py' for name in LOADERS]:
        dest=B/path
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(src/path, dest)
        sp.run([sys.executable, dest],check=True)


LOADERS=['fabric','forge','neoforge']
DIST=B/'dist'
def package(loader):
    base=Path(loader)/'src'
    local=B/loader/'compiled'
    if local.is_dir():shutil.rmtree(local)
    files=list((base/'26_4/java').rglob('*.java'))
    javac(loader+'-real',files,local,CP+[B/loader/'libs/*'])
    dist=DIST/f'xiaozhi-voice-{loader}-26.4-{VERSION}.jar'
    dist.parent.mkdir(exist_ok=True)
    data={'META-INF/MANIFEST.MF':b'Manifest-Version: 1.0\r\nAutomatic-Module-Name: com.xiaozhi.voice\r\n\r\n'}
    def addtree(root,prefix=''):
        for f in root.rglob('*'):
            if not f.is_file():continue
            key=prefix+f.relative_to(root).as_posix()
            buf=f.read_bytes()
            if key.endswith('/lang/zh_cn.json') or key.endswith('/lang/en_us.json'):
                d=json.loads(buf);d['key.category.xiaozhi-voice.voice']=d['category.xiaozhi_voice'];buf=json.dumps(d,ensure_ascii=False,indent=2).encode()
            if key.endswith('.toml') or key=='fabric.mod.json':
                buf=buf.replace(b'${mod_version}', VERSION.encode())
                assert VERSION in buf.decode('utf8') and '26.4' in buf.decode('utf8')
            if key=='xiaozhi-voice-version.txt':buf=buf.replace(b'${mod_version}',VERSION.encode())
            assert key not in data,key
            data[key]=buf
    for d in [OUT,local,Path('audio/src/main/resources'),Path('protocol/src/main/resources'),Path('common-mc/src/main/resources'),base/'26_4/resources']:addtree(d)
    addtree(base/'main/resources/assets','assets/')
    addtree(Path('audio/licenses'),'META-INF/licenses/')
    for f,name in [('LICENSE','Xiaozhi-Voice-MIT.txt'),('audio/LICENSE','MC-U-Team-Apache-2.0.txt'),('audio/NOTICE.md','Audio-NOTICE.md')]:data['META-INF/licenses/'+name]=Path(f).read_bytes()
    for jar in sorted((B/'opus').glob('lwjgl-opus-3.4.3*.jar')):
        with zipfile.ZipFile(jar) as z:
            for k in z.namelist():
                if k.endswith('/') or k.endswith('module-info.class') or k in ['META-INF/INDEX.LIST','META-INF/MANIFEST.MF']:continue
                entry=z.read(k)
                if k in data and data[k]!=entry:raise ValueError('Conflicting native: '+k)
                data[k]=entry
    # A metadata-only or server-only jar can compile but cannot be distributed as universal.
    common={'com/xiaozhi/voice/mc/client/VoiceCaptionBubbles.class','com/xiaozhi/voice/mc/client/VoiceHudFaces.class',
            'com/xiaozhi/voice/mc/client/VoicePanelScreen.class','com/xiaozhi/voice/audio/filter/RnnoiseCall.class'}
    if not common <= data.keys(): raise ValueError('Missing shared classes: '+str(common-data.keys()))
    meta={'fabric':'fabric.mod.json','forge':'META-INF/mods.toml','neoforge':'META-INF/neoforge.mods.toml'}
    if set(meta.values()) & data.keys() != {meta[loader]}: raise ValueError('Loader metadata mismatch')
    if not any(k.startswith('com/xiaozhi/voice/'+loader+'/') and 'Client' in k and k.endswith('.class') for k in data):
        raise ValueError('Missing client entrypoint: '+loader)
    assert data['xiaozhi-voice-version.txt'].strip().decode()==VERSION
    assert len([k for k in data if k.endswith(('opus.dll','libopus.so','libopus.dylib'))])==6
    assert {'org/lwjgl/util/opus/Opus.class','com/xiaozhi/voice/mc/client/VoiceHud.class','com/xiaozhi/voice/mc/VoiceServerManager.class'}<=data.keys()
    assert not any(k.startswith(('net/minecraft','net/fabricmc','org/lwjgl/system/')) for k in data)
    tmp=dist.with_suffix('.tmp')
    with zipfile.ZipFile(tmp,'w',zipfile.ZIP_DEFLATED) as z:
        for k,v in data.items():
            info=zipfile.ZipInfo(k,(2026,12,8,0,0,0));info.compress_type=zipfile.ZIP_DEFLATED
            z.writestr(info,v)
    with zipfile.ZipFile(tmp) as z:assert z.testzip() is None
    tmp.replace(dist)
    print(dist,dist.stat().st_size,len(data),hashlib.sha256(dist.read_bytes()).hexdigest())

def main():
    args=sys.argv[1:]
    if set(args)-set(LOADERS+['--prepare']):
        sys.exit('Usage: build.py [--prepare] [fabric forge neoforge]')
    if '--prepare' in args:
        prepare()
    # Never reuse temporary classes or loader-specific test stubs in a release jar.
    if not (MC/'client.jar').exists():
        sys.exit('Run with --prepare to fetch Minecraft 26.4 dependencies.')
    if OUT.exists():shutil.rmtree(OUT)
    core()
    shared()
    requested=[x for x in LOADERS if x in args] or LOADERS
    for loader in requested:
        package(loader)
    if requested==LOADERS:
        jars=[DIST/f'xiaozhi-voice-{loader}-26.4-{VERSION}.jar' for loader in requested]
        (DIST/'SHA256SUMS.txt').write_text(''.join(hashlib.sha256(f.read_bytes()).hexdigest()+'  '+f.name+'\n' for f in jars),encoding='ascii',newline='\n')

if __name__=='__main__':main()
