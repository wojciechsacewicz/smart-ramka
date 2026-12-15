import type { DisplayPreferences, FrameSettings, ScreensaverBackground, SettingsPatch, SlideshowEditor } from './schema';
import type { CropFit } from './photos';

export function albumFrom(settings: FrameSettings): SlideshowEditor {
  const bg = settings.display.screensaver.background;
  const editor = settings.slideshowEditor;
  const album: SlideshowEditor = editor
    ? { ...editor, sourceAssetIds: [...editor.sourceAssetIds], slides: [...editor.slides] }
    : { renderVersion: 2, sourceAssetIds: [], slides: [] };
  if (bg.kind === 'slideshow' && !editor) {
    album.sourceAssetIds = [...bg.assetIds];
    album.slides = bg.assetIds.map((assetId, index) => ({ assetId, sources: [index], ...framing('cover') }));
  } else if (bg.kind === 'image' && !album.slides.some(slide => slide.assetId === bg.assetId)) {
    appendSlide(album, bg.assetId, [bg.assetId], 'cover');
  }
  return album;
}

export function framing(fit: CropFit) {
  return {
    fit: fit === 'cover' ? 'cover' : 'contain',
    background: fit === 'black' ? 'black' : 'blur',
  } as const;
}

export function appendSlide(album: SlideshowEditor, assetId: string, ids: string[], fit: CropFit) {
  const sources = ids.map(id => {
    const index = album.sourceAssetIds.indexOf(id);
    return index < 0 ? album.sourceAssetIds.push(id) - 1 : index;
  });
  album.slides.push({ assetId, sources, ...framing(fit) });
}

export function removeSlide(album: SlideshowEditor, index: number) {
  const [removed] = album.slides.splice(index, 1);
  const obsolete = new Set(removed.sources);
  for (const slide of album.slides) for (const source of slide.sources) obsolete.delete(source);
  const indices: number[] = [];
  let next = 0;
  album.sourceAssetIds = album.sourceAssetIds.filter((_, i) => {
    if (obsolete.has(i)) return false;
    indices[i] = next++;
    return true;
  });
  album.slides = album.slides.map(slide => ({ ...slide, sources: slide.sources.map(i => indices[i]) }));
}

export function albumPatch(
  patch: SettingsPatch & { display: DisplayPreferences },
  album: SlideshowEditor,
  intervalSeconds: number,
): SettingsPatch {
  const bg = patch.display.screensaver.background;
  const background: ScreensaverBackground = album.slides.length
    ? {
        kind: 'slideshow',
        fit: 'cover',
        transition: { kind: 'fade', durationMs: 700 },
        ...(bg.kind === 'slideshow' ? bg : {}),
        assetIds: album.slides.map(slide => slide.assetId),
        intervalSeconds,
      }
    : bg.kind === 'palette' ? bg : { kind: 'palette', palette: 'dark' };
  return {
    ...patch,
    display: { ...patch.display, screensaver: { ...patch.display.screensaver, background } },
    slideshowEditor: album,
  };
}
