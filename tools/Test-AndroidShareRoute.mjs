import assert from 'node:assert/strict';
import { readFileSync, mkdtempSync, writeFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve, sep } from 'node:path';
import { spawnSync } from 'node:child_process';

const main = readFileSync(new URL('../app/src/main/java/app/easyddl/android/MainActivity.java', import.meta.url), 'utf8');
const classifier = main.slice(main.indexOf('    private enum IncomingRoute'), main.indexOf('    private void handleIntent'));
const entry = main.slice(main.indexOf('    @Override protected void onNewIntent'), main.indexOf('    private void acceptIntent'));
assert.ok(classifier.includes('incomingRoute(Intent intent)'));
assert.ok(entry.includes('onNewIntent(Intent intent)'));
const handler = main.slice(main.indexOf('    private void handleIntent'), main.indexOf('    private void openDeadlineWidget'));
assert.match(handler, /if \(route == IncomingRoute\.IGNORE \|\| route == IncomingRoute\.MAIN\) return;/);
const dialog = main.slice(main.indexOf('    private void importDialog'), main.indexOf('    private void withdrawIntakePreview'));
assert.match(dialog, /setOnClickListener\(view -> confirmAssignmentLeave\(\(\) -> \{[\s\S]*?store\.captureImport\(prepared\)[\s\S]*?openedId = items\.size\(\) == 1[\s\S]*?}\)\);/);

const jdk = process.argv[2] ?? process.env.JAVA_HOME;
assert.ok(jdk, 'Supply an existing JDK directory');
const parent = resolve(tmpdir());
const stage = mkdtempSync(join(parent, 'easyddl-android-share-'));
assert.ok(resolve(stage).startsWith(parent + sep));
const source = [
'public class AndroidShareRoute {',
'    static class Intent {',
'        static final String ACTION_MAIN="MAIN", ACTION_SEND="SEND", EXTRA_TEXT="text";',
'        String action, mime; CharSequence text; long id;',
'        Intent(String action,String mime,CharSequence text,long id){this.action=action;this.mime=mime;this.text=text;this.id=id;}',
'        String getAction(){return action;} String getType(){return mime;}',
'        CharSequence getCharSequenceExtra(String key){return text;}',
'        boolean hasExtra(String key){return id!=-1;} long getLongExtra(String key,long fallback){return id;}',
'    }',
'    static class DeadlineWidget { static final String OPEN="widget"; }',
'    static class Reminders { static final String OPEN_ENTRY="entry"; }',
'    static class Activity { protected void onNewIntent(Intent intent) {} }',
'    static class MainActivity extends Activity {',
'        boolean onboardingActive, allow; int handled, accepted, renders, guards;',
'        static class Updates { int reopened; void reopen(){reopened++;} }',
'        Updates updates=new Updates();',
'        void handleIntent(Intent intent){handled++; onboardingActive=false;}',
'        void acceptIntent(Intent intent){accepted++;}',
'        void render(boolean unused){renders++;}',
'        void confirmAssignmentLeave(Runnable leave){guards++; if(allow)leave.run();}',
 classifier,
 entry,
'        static void check(Intent intent, IncomingRoute expected){if(incomingRoute(intent)!=expected)throw new AssertionError(expected);}',
'        static void run(){',
'            check(null,IncomingRoute.IGNORE);',
'            check(new Intent("unknown",null,null,5),IncomingRoute.IGNORE);',
'            check(new Intent("SEND","text/plain","",-1),IncomingRoute.IGNORE);',
'            check(new Intent("SEND","text/plain","   ",-1),IncomingRoute.IGNORE);',
'            check(new Intent("SEND","text/html","sample",-1),IncomingRoute.IGNORE);',
'            var share=new Intent("SEND","text/plain","sample",-1); check(share,IncomingRoute.SHARE);',
'            var main=new Intent("MAIN",null,null,-1); check(main,IncomingRoute.MAIN);',
'            var reminder=new Intent(null,null,null,5); check(reminder,IncomingRoute.REMINDER);',
'            var widget=new Intent("widget",null,null,-1); check(widget,IncomingRoute.WIDGET);',
'            check(new Intent("MAIN",null,null,5),IncomingRoute.REMINDER);',
'            var a=new MainActivity(); a.onNewIntent(null); a.onNewIntent(new Intent("unknown",null,null,5));',
'            if(a.handled+a.accepted+a.renders+a.guards+a.updates.reopened!=0)throw new AssertionError("invalid intent changed state");',
'            a.onNewIntent(share); if(a.handled!=1||a.accepted!=0||a.renders!=0||a.guards!=0)throw new AssertionError("share re-rendered current item");',
'            a.onboardingActive=true; a.onNewIntent(share); if(a.handled!=2||a.renders!=1||a.onboardingActive)throw new AssertionError("share did not leave guide");',
'            a.onNewIntent(widget);a.onNewIntent(reminder);if(a.accepted!=0||a.guards!=2)throw new AssertionError("unguarded navigation");',
'            a.allow=true;a.onNewIntent(widget);a.onNewIntent(reminder);if(a.accepted!=2||a.guards!=4)throw new AssertionError("confirmed navigation lost");',
'            a.onNewIntent(main);if(a.accepted!=3||a.updates.reopened!=1)throw new AssertionError("ordinary main reopen lost");',
'        }',
'    }',
'    public static void main(String[] args){MainActivity.run();System.out.println("PASS 10 actual classifier cases + 6 actual onNewIntent dispatch assertions");}',
'}',
].join('\n');
try {
  const file = join(stage, 'AndroidShareRoute.java');
  writeFileSync(file, source);
  const executable=process.platform==='win32'?'java.exe':'java';
  const result=spawnSync(join(jdk,'bin',executable),['-Duser.home='+stage,'-Djava.io.tmpdir='+stage,file],{encoding:'utf8'});
  assert.equal(result.status,0,result.stderr||result.error?.message);
  process.stdout.write(result.stdout);
} finally {
  rmSync(stage,{recursive:true,force:true});
}
