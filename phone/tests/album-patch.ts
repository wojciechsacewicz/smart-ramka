import { readFileSync } from 'node:fs';
import { albumFrom, albumPatch, appendSlide, removeSlide } from '../src/album.ts';

const { settings, source, slide, remove } = JSON.parse(readFileSync(0, 'utf8'));
const album = albumFrom(settings);
if (remove) removeSlide(album, 0);
else appendSlide(album, slide, [source], 'blur');
const patch = { expectedRevision: settings.revision, display: settings.display };
process.stdout.write(JSON.stringify(albumPatch(patch, album, settings.display.screensaver.background.intervalSeconds)));
