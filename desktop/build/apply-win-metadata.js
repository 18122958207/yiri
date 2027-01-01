// 在 Linux 上给打包好的 Windows exe 写入图标与版本信息（纯 JS，不依赖 wine）
const fs = require('fs');
const path = require('path');
const ResEdit = require('resedit');
const { NtExecutable, NtExecutableResource, Data, Resource } = ResEdit;

const root = path.join(__dirname, '..');
const exePath = process.argv[2] || path.join(root, 'dist', '一日-win32-x64', '一日.exe');
const icoPath = path.join(root, 'assets', 'icon.ico');

const exe = NtExecutable.from(fs.readFileSync(exePath), { ignoreCert: true });
const res = NtExecutableResource.from(exe);

// 1) 替换图标（保留原有图标组 ID）
const iconFile = Data.IconFile.from(fs.readFileSync(icoPath));
const groups = Resource.IconGroupEntry.fromEntries(res.entries);
if (!groups.length) throw new Error('exe 中没有图标组');
for (const g of groups) {
  Resource.IconGroupEntry.replaceIconsForResource(
    res.entries,
    g.id,
    g.lang || 1033,
    iconFile.icons.map((item) => item.data)
  );
}

// 2) 写入版本信息
const vis = Resource.VersionInfo.fromEntries(res.entries);
const vi = vis[0] || Resource.VersionInfo.createEmpty();
vi.setFileVersion(1, 1, 0, 0, 1033);
vi.setProductVersion(1, 1, 0, 0, 1033);
vi.setStringValues(
  { lang: 1033, codepage: 1200 },
  {
    CompanyName: '一日',
    FileDescription: '一日 · 电脑版任务与时间管理',
    FileVersion: '1.1.0',
    InternalName: '一日',
    LegalCopyright: 'Copyright © 2026 一日',
    OriginalFilename: '一日.exe',
    ProductName: '一日',
    ProductVersion: '1.1.0'
  }
);
vi.outputToResourceEntries(res.entries);

res.outputResource(exe);
const out = Buffer.from(exe.generate());
const tmp = exePath + '.tmp';
fs.writeFileSync(tmp, out);
fs.renameSync(tmp, exePath);
console.log('METADATA_OK ' + exePath + ' bytes=' + out.length);
