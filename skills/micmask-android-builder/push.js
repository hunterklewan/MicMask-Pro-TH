const fs = require('fs');
const path = require('path');
const os = require('os');

let token = process.env.KAGGLE_KEY || '';
if (!token) {
  const p = path.join(os.homedir(), '.kaggle', 'token');
  if (fs.existsSync(p)) token = fs.readFileSync(p, 'utf-8').trim();
}
if (!token) { console.error('No Kaggle token'); process.exit(1); }

const kernelSlug = 'autoscreenlineman/micmask-pro-th-build';
const build = fs.readFileSync(path.join(__dirname, 'build.sh'), 'utf-8');
const ksB64 = fs.readFileSync('/data/data/com.termux/files/home/micmask-kaggle/micmask-test.keystore').toString('base64');

const driver = `import subprocess, sys, base64
build = ${JSON.stringify(build)}
open('/kaggle/working/build.sh','w').write(build)
open('/kaggle/working/micmask-test.keystore','wb').write(base64.b64decode('${ksB64}'))
p = subprocess.Popen(['bash','/kaggle/working/build.sh'], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, bufsize=1)
for line in iter(p.stdout.readline, ''):
    sys.stdout.write(line); sys.stdout.flush()
p.stdout.close(); p.wait()
print('RETURNCODE', p.returncode)
sys.exit(p.returncode)
`;

const notebook = {
  cells: [{ cell_type: 'code', execution_count: null, metadata: {}, outputs: [], source: driver.split('\n').map(l => l + '\n') }],
  metadata: { kernelspec: { display_name: 'Python 3', language: 'python', name: 'python3' }, language_info: { name: 'python' } },
  nbformat: 4, nbformat_minor: 2,
};

const payload = {
  slug: kernelSlug,
  newTitle: 'MicMask Pro TH Build',
  text: JSON.stringify(notebook),
  language: 'python',
  kernelType: 'notebook',
  isPrivate: true,
  enableGpu: false,
  enableInternet: true,
  datasetSources: [],
  competitionSources: [],
  kernelSources: [],
};

(async () => {
  const res = await fetch('https://www.kaggle.com/api/v1/kernels/push', {
    method: 'POST',
    headers: { 'Authorization': 'Bearer ' + token, 'Content-Type': 'application/json' },
    body: JSON.stringify(payload),
  });
  const txt = await res.text();
  console.log('HTTP', res.status);
  console.log(txt.slice(0, 2000));
})();
