"""Turns the Shelter source into Private Space: adds the lock layer, branding, and icon."""
import glob, os, re, shutil, sys

SRC = 'privatespace'
PKG_DIR = 'net/typeblog/shelter/ps'

# ---- find the app module (the manifest that has the LAUNCHER activity) ----
cands = []
for p in glob.glob('**/AndroidManifest.xml', recursive=True):
    if '/build/' in p or p.startswith('build/'):
        continue
    if 'android.intent.category.LAUNCHER' in open(p, encoding='utf-8').read():
        cands.append(p)
print('manifest candidates:', cands)
if len(cands) != 1:
    sys.exit('Expected exactly one manifest with a LAUNCHER activity')
mp = cands[0]
if not mp.replace('\\', '/').endswith('src/main/AndroidManifest.xml'):
    sys.exit('Unexpected manifest location: ' + mp)
module = os.path.dirname(os.path.dirname(os.path.dirname(mp))) or '.'
print('app module:', module)

java_dst = os.path.join(module, 'src/main/java', PKG_DIR)
os.makedirs(java_dst, exist_ok=True)
for f in ('PrivateSpace.java', 'LockActivity.java', 'SecurityActivity.java', 'GuardProvider.java'):
    shutil.copy(os.path.join(SRC, f), os.path.join(java_dst, f))
print('copied java sources')

s = open(mp, encoding='utf-8').read()

# ---- base package, used to resolve relative activity names ----
base_pkg = None
m = re.search(r'<manifest[^>]*\spackage="([^"]+)"', s, re.S)
if m:
    base_pkg = m.group(1)
if not base_pkg:
    for gp in (os.path.join(module, 'build.gradle'), os.path.join(module, 'build.gradle.kts')):
        if os.path.exists(gp):
            m = re.search(r'namespace\s*=?\s*[\'"]([^\'"]+)[\'"]', open(gp, encoding='utf-8').read())
            if m:
                base_pkg = m.group(1)
                break
base_pkg = base_pkg or 'net.typeblog.shelter'
print('base package:', base_pkg)

# ---- original launcher activity ----
li = s.find('android.intent.category.LAUNCHER')
start = s.rfind('<activity', 0, li)
m = re.match(r'<activity(-alias)?\b[^>]*>', s[start:], re.S)
if not m:
    print(s[:6000])
    sys.exit('Could not read the launcher activity tag')
tag = m.group(0)
attr = 'android:targetActivity' if m.group(1) else 'android:name'
nm = re.search(attr + r'\s*=\s*"([^"]+)"', tag)
if not nm:
    print(tag)
    sys.exit('Could not read the launcher activity name')
target = nm.group(1)
if target.startswith('.'):
    target = base_pkg + target
elif '.' not in target:
    target = base_pkg + '.' + target
print('original launcher activity:', target)
open(os.path.join(java_dst, 'LauncherTarget.java'), 'w').write(
    'package net.typeblog.shelter.ps;\n\npublic final class LauncherTarget {\n'
    '    private LauncherTarget() {}\n    public static final String NAME = "' + target + '";\n}\n')

# LockActivity becomes the only launcher
s, removed = re.subn(r'<category\s+android:name="android\.intent\.category\.LAUNCHER"\s*/>', '', s)
print('launcher categories removed:', removed)

components = '''
        <activity
            android:name="net.typeblog.shelter.ps.LockActivity"
            android:exported="true"
            android:theme="@android:style/Theme.DeviceDefault.NoActionBar">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
        <activity
            android:name="net.typeblog.shelter.ps.SecurityActivity"
            android:exported="false"
            android:theme="@android:style/Theme.DeviceDefault.NoActionBar" />
        <provider
            android:name="net.typeblog.shelter.ps.GuardProvider"
            android:authorities="${applicationId}.psguard"
            android:exported="false"
            android:initOrder="100" />
    '''
if '</application>' not in s:
    sys.exit('No </application> tag in manifest')
s = s.replace('</application>', components + '</application>', 1)

# ---- icon ----
icon_dir = os.path.join(module, 'src/main/res/drawable')
os.makedirs(icon_dir, exist_ok=True)
open(os.path.join(icon_dir, 'ps_icon.xml'), 'w').write('''<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp" android:height="108dp"
    android:viewportWidth="108" android:viewportHeight="108">
    <path android:fillColor="#3E7BFF"
        android:pathData="M54,54m-54,0a54,54 0,1 1,108 0a54,54 0,1 1,-108 0"/>
    <path android:fillColor="#FFFFFF"
        android:pathData="M38,50h32a4,4 0,0 1,4 4v20a4,4 0,0 1,-4 4h-32a4,4 0,0 1,-4 -4v-20a4,4 0,0 1,4 -4z"/>
    <path android:strokeColor="#FFFFFF" android:strokeWidth="5" android:fillColor="#00000000"
        android:pathData="M42,50v-8a12,12 0,0 1,24 0v8"/>
</vector>
''')

# ---- application tag: icon, label, no backup ----
app_tag = re.search(r'<application\b[^>]*>', s, re.S)
if not app_tag:
    sys.exit('No <application> tag found')
old_tag = app_tag.group(0)
t = re.sub(r'\s+android:roundIcon="[^"]*"', '', old_tag)

def set_attr(tag, name, value):
    if re.search(name + '="[^"]*"', tag):
        return re.sub(name + '="[^"]*"', name + '="' + value + '"', tag, count=1)
    return tag.replace('<application', '<application ' + name + '="' + value + '"', 1)

t = set_attr(t, 'android:icon', '@drawable/ps_icon')
t = set_attr(t, 'android:label', 'Private Space')
t = set_attr(t, 'android:allowBackup', 'false')
wanted = ['android:icon', 'android:label', 'android:allowBackup']
mrep = re.search(r'tools:replace="([^"]*)"', t)
if mrep:
    have = [x.strip() for x in mrep.group(1).split(',') if x.strip()]
    for w in wanted:
        if w not in have:
            have.append(w)
    t = t.replace(mrep.group(0), 'tools:replace="' + ','.join(have) + '"')
else:
    t = t.replace('<application', '<application tools:replace="' + ','.join(wanted) + '"', 1)
s = s.replace(old_tag, t, 1)
if 'xmlns:tools=' not in s:
    s = s.replace('<manifest', '<manifest xmlns:tools="http://schemas.android.com/tools"', 1)
open(mp, 'w', encoding='utf-8').write(s)
print('manifest patched')

# ---- gradle: biometric dependency (+ AndroidX flag if the project lacks it) ----
done = False
for gp, dep in ((os.path.join(module, 'build.gradle'), '    implementation "androidx.biometric:biometric:1.1.0"'),
                (os.path.join(module, 'build.gradle.kts'), '    implementation("androidx.biometric:biometric:1.1.0")')):
    if os.path.exists(gp):
        g = open(gp, encoding='utf-8').read()
        g += '\ndependencies {\n' + dep + '\n}\n'
        open(gp, 'w', encoding='utf-8').write(g)
        print('gradle patched:', gp)
        done = True
        break
if not done:
    sys.exit('No app gradle file found in ' + module)

props = 'gradle.properties'
text = open(props, encoding='utf-8').read() if os.path.exists(props) else ''
print('gradle.properties:\n' + text)
if 'android.useAndroidX' not in text:
    with open(props, 'a', encoding='utf-8') as fh:
        fh.write('\nandroid.useAndroidX=true\nandroid.enableJetifier=true\n')
    print('added useAndroidX')
