"""Run the compiled release MusicRemote against two synthetic players. No device or playback."""
from pathlib import Path
from tempfile import TemporaryDirectory
import os
import subprocess

root = Path(__file__).resolve().parents[1]
classes = root / 'app/build/tmp/kotlin-classes/release'
assert (classes/'com/mcnaveen/watchrelay/service/MusicRemote.class').is_file(), 'Build the Android release first'
cache = Path(os.environ.get('GRADLE_USER_HOME', Path.home()/'.gradle')) / 'caches/modules-2/files-2.1'
stdlib = next(cache.glob('org.jetbrains.kotlin/kotlin-stdlib/2.2.0/*/kotlin-stdlib-2.2.0.jar'))
jsonjar = next(cache.glob('org.json/json/20240303/*/json-20240303.jar'))
jdk = Path(os.environ['JAVA_HOME']) / 'bin'
sources = {
    'com.mcnaveen.watchrelay.service.WatchRelayListener': '',
    'android.content.ComponentName': 'public ComponentName(Context ctx, Class<?> cls){}',
    'android.content.Context': """
        public android.media.session.MediaSessionManager manager = new android.media.session.MediaSessionManager();
        public Object getSystemService(Class<?> type){return manager;}
        public android.content.pm.PackageManager getPackageManager(){return new android.content.pm.PackageManager();}
    """,
    'android.content.pm.PackageManager': """
        public ApplicationInfo getApplicationInfo(String name,int flags){return new ApplicationInfo();}
        public CharSequence getApplicationLabel(ApplicationInfo info){return "테스트 플레이어";}
    """,
    'android.content.pm.ApplicationInfo':'',
    'android.media.MediaDescription':"""
        public CharSequence getTitle(){return "설명 제목";}
        public CharSequence getSubtitle(){return "설명 아티스트";}
    """,
    'android.media.MediaMetadata':"""
        public String getString(String key){return key.endsWith(".TITLE") ? "테스트 곡" : null;}
        public MediaDescription getDescription(){return new MediaDescription();}
    """,
    'android.view.KeyEvent':"""
        public int action, key;
        public KeyEvent(int a, int k){action=a;key=k;}
        public static KeyEvent changeAction(KeyEvent e,int a){return new KeyEvent(a,e.key);}
    """,
    'android.media.session.MediaSession':'public static final class Token {}',
    'android.media.session.PlaybackState':"""
        public int state=2;
        public long flags=2|4|16|32;
        public int getState(){return state;}
        public long getActions(){return flags;}
    """,
    'android.media.session.MediaSessionManager':"""
        public boolean denied=false;
        public java.util.List<MediaController> sessions=new java.util.ArrayList<>();
        public java.util.List<MediaController> getActiveSessions(android.content.ComponentName name){
            if (denied) throw new SecurityException();
            return sessions;
        }
    """,
    'android.media.session.MediaController':"""
        public java.util.List<String> log=new java.util.ArrayList<>();
        public MediaSession.Token token=new MediaSession.Token();
        public PlaybackState state=new PlaybackState();
        public PlaybackInfo info=new PlaybackInfo();
        public PlaybackState getPlaybackState(){return state;}
        public MediaSession.Token getSessionToken(){return token;}
        public PlaybackInfo getPlaybackInfo(){return info;}
        public String getPackageName(){return "example.player";}
        public android.media.MediaMetadata getMetadata(){return new android.media.MediaMetadata();}
        public class TransportControls {
            public void play(){log.add("play");state.state=3;}
            public void pause(){log.add("pause");state.state=2;}
            public void skipToNext(){log.add("next");}
            public void skipToPrevious(){log.add("prev");}
        }
        public static class PlaybackInfo {
            public int volume=4, control=2;
            public int getMaxVolume(){return 10;}
            public int getCurrentVolume(){return volume;}
            public int getVolumeControl(){return control;}
        }
        public TransportControls getTransportControls(){return new TransportControls();}
        public boolean dispatchMediaButtonEvent(android.view.KeyEvent event){
            if(event.key!=85)throw new AssertionError("unexpected media key");
            log.add("key"+event.action);
            if(event.action==1) state.state=state.state==3?2:3;
            return true;
        }
        public void adjustVolume(int direction,int flags){
            info.volume+=direction;
            log.add("volume"+direction);
        }
    """,
    'check.MediaCheck':"""
        private static final android.content.Context context=new android.content.Context();
        private static final com.mcnaveen.watchrelay.service.MusicRemote remote=
            new com.mcnaveen.watchrelay.service.MusicRemote(context);
        private static String ref="";
        private static int seq=0;
        private static org.json.JSONObject send(String action,boolean enabled){
            var command=new com.mcnaveen.watchrelay.delivery.RelaySession.Command(action,++seq,ref);
            var result=remote.handle(command,enabled);
            assert result.getInt("reply")==seq;
            return result;
        }
        public static void main(String[] args){
            assert send("status",true).has("error");
            var a=new android.media.session.MediaController();
            var b=new android.media.session.MediaController();
            b.state.state=3;
            context.manager.sessions.add(a);
            context.manager.sessions.add(b);
            var first=send("status",true);
            assert first.getString("track").equals("테스트 곡") && first.getString("artist").equals("설명 아티스트");
            assert first.getInt("volume")==40 && first.getBoolean("playing");
            ref=first.getString("target");
            assert send("next",false).has("error") && b.log.isEmpty();
            assert send("play",true).has("error") && b.log.isEmpty();
            for(String op: java.util.List.of("next","prev","louder","quieter","pause")){
                var reply=send(op,true);
                assert !reply.has("error") : reply;
                if(op.equals("louder"))assert reply.getInt("volume")==50;
            }
            // Pausing B makes A the selected paused session. A stale command must never start A.
            assert send("play",true).has("error") && a.log.isEmpty();
            assert b.log.equals(java.util.List.of("next","prev","volume1","volume-1","pause")):b.log;
            context.manager.sessions.remove(a);
            ref=send("status",true).getString("target");
            assert send("play",true).getBoolean("playing");
            b.info.control=0;
            assert send("louder",true).has("error") && b.info.volume==4;
            b.state.flags=512;
            assert !send("pause",true).getBoolean("playing");
            assert send("play",true).getBoolean("playing");
            assert b.log.subList(5,b.log.size()).equals(java.util.List.of("play","key0","key1","key0","key1")) : b.log;
            context.manager.denied=true;
            assert send("status",true).getString("error").contains("알림 접근");
            assert b.log.size()==10;
            System.out.println("PASS: compiled Android controller, six controls, toggle fallback, two players, disabled controls and revoked permission");
        }
    """
}
with TemporaryDirectory(prefix='zavis-media-') as scratch:
    tmp = Path(scratch)
    cp = os.pathsep.join(map(str, [tmp,classes,stdlib,jsonjar]))
    paths = []
    for fqcn,body in sources.items():
        namespace, name = fqcn.rsplit('.',1)
        p = tmp / (fqcn.replace('.','/')+'.java')
        p.parent.mkdir(parents=True,exist_ok=True)
        p.write_text('package '+namespace+'; public class '+name+' {\n'+body+'\n}',encoding='utf-8')
        paths.append(str(p))
    subprocess.run([str(jdk/'javac'),'-J-Xmx192m','-encoding','UTF-8','-d',str(tmp),'-classpath',cp,*paths],check=True)
    subprocess.run([str(jdk/'java'),'-Xmx128m','-ea','-classpath',cp,'check.MediaCheck'],check=True)
