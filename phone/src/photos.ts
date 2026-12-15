export const SLIDE_WIDTH = 1280;
export const SLIDE_HEIGHT = 800;
const MAX_SLIDE_BYTES = 1020 * 1024;

export type CropFit = 'cover' | 'blur' | 'black';

export interface CropState {
  fit: CropFit;
  zoom: number;
  panX: number;
  panY: number;
}

export interface DecodedImage {
  width: number;
  height: number;
  source: CanvasImageSource;
  close: () => void;
}

export function defaultCropFor(width: number, height: number): CropState {
  return {
    fit: height > width * 1.05 ? 'blur' : 'cover',
    zoom: 1,
    panX: 0,
    panY: 0,
  };
}

export function clampCrop(crop: CropState): CropState {
  return {
    fit: crop.fit,
    zoom: Math.max(1, Math.min(3, crop.zoom)),
    panX: Math.max(-1, Math.min(1, crop.panX)),
    panY: Math.max(-1, Math.min(1, crop.panY)),
  };
}

export function computeCoverRect(
  sw: number,
  sh: number,
  dw: number,
  dh: number,
  zoom = 1,
  panX = 0,
  panY = 0,
): { sx: number; sy: number; rw: number; rh: number } {
  const safeZoom = Math.max(1, Math.min(3, zoom));
  const baseScale = Math.max(dw / sw, dh / sh);
  const scale = baseScale * safeZoom;
  const rw = Math.min(sw, dw / scale);
  const rh = Math.min(sh, dh / scale);
  const maxOffsetX = Math.max(0, (sw - rw) / 2);
  const maxOffsetY = Math.max(0, (sh - rh) / 2);
  const sx = (sw - rw) / 2 + Math.max(-1, Math.min(1, panX)) * maxOffsetX;
  const sy = (sh - rh) / 2 + Math.max(-1, Math.min(1, panY)) * maxOffsetY;
  return { sx, sy, rw, rh };
}

export function computeContainRect(
  sw: number,
  sh: number,
  dw: number,
  dh: number,
  zoom = 1,
  panX = 0,
  panY = 0,
): { dx: number; dy: number; width: number; height: number } {
  const safeZoom = Math.max(1, Math.min(3, zoom));
  const scale = Math.min(dw / sw, dh / sh) * safeZoom;
  const width = sw * scale;
  const height = sh * scale;
  const extraX = Math.max(0, (width - dw) / 2);
  const extraY = Math.max(0, (height - dh) / 2);
  const dx = (dw - width) / 2 - Math.max(-1, Math.min(1, panX)) * extraX;
  const dy = (dh - height) / 2 - Math.max(-1, Math.min(1, panY)) * extraY;
  return { dx, dy, width, height };
}

export async function decodeImage(blob: Blob, readErrorText: string): Promise<DecodedImage> {
  if (typeof createImageBitmap === 'function') {
    const bmp = await createImageBitmap(blob, { imageOrientation: 'from-image' });
    return {
      width: bmp.width,
      height: bmp.height,
      source: bmp,
      close: () => bmp.close(),
    };
  }
  return await new Promise<DecodedImage>((resolve, reject) => {
    const url = URL.createObjectURL(blob);
    const img = new Image();
    img.onload = () => {
      resolve({
        width: img.naturalWidth || img.width,
        height: img.naturalHeight || img.height,
        source: img,
        close: () => URL.revokeObjectURL(url),
      });
    };
    img.onerror = () => {
      URL.revokeObjectURL(url);
      reject(new Error(readErrorText));
    };
    img.src = url;
  });
}

function drawCover(
  ctx: CanvasRenderingContext2D,
  src: DecodedImage,
  dx: number,
  dy: number,
  dw: number,
  dh: number,
  zoom = 1,
  panX = 0,
  panY = 0,
): void {
  const { sx, sy, rw, rh } = computeCoverRect(src.width, src.height, dw, dh, zoom, panX, panY);
  ctx.drawImage(src.source, sx, sy, rw, rh, dx, dy, dw, dh);
}

export function drawSlideToCanvas(
  canvas: HTMLCanvasElement,
  sources: DecodedImage[],
  crop?: CropState,
): void {
  const W = canvas.width;
  const H = canvas.height;
  const ctx = canvas.getContext('2d');
  if (!ctx) return;
  ctx.imageSmoothingEnabled = true;
  ctx.imageSmoothingQuality = 'high';

  ctx.fillStyle = '#050608';
  ctx.fillRect(0, 0, W, H);

  if (sources.length === 2) {
    const gap = Math.round((8 * W) / SLIDE_WIDTH);
    const half = (W - gap) / 2;
    drawCover(ctx, sources[0], 0, 0, half, H);
    drawCover(ctx, sources[1], half + gap, 0, half, H);
    return;
  }

  const img = sources[0];
  if (!img) return;
  const effective = clampCrop(crop || defaultCropFor(img.width, img.height));
  if (effective.fit === 'cover') {
    drawCover(ctx, img, 0, 0, W, H, effective.zoom, effective.panX, effective.panY);
    return;
  }

  if (effective.fit === 'blur') {
    const blurPx = Math.round((28 * W) / SLIDE_WIDTH);
    const bleed = Math.round((40 * W) / SLIDE_WIDTH);
    ctx.save();
    ctx.filter = `blur(${blurPx}px) brightness(0.45)`;
    drawCover(ctx, img, -bleed, -bleed, W + bleed * 2, H + bleed * 2);
    ctx.restore();
  }

  const rect = computeContainRect(img.width, img.height, W, H, effective.zoom, effective.panX, effective.panY);
  ctx.drawImage(img.source, rect.dx, rect.dy, rect.width, rect.height);
}

export async function renderSlideBlob(sources: DecodedImage[], crop?: CropState): Promise<Blob> {
  const canvas = document.createElement('canvas');
  canvas.width = SLIDE_WIDTH;
  canvas.height = SLIDE_HEIGHT;
  drawSlideToCanvas(canvas, sources, crop);

  for (const quality of [0.93, 0.88, 0.82]) {
    const blob = await canvasToJpeg(canvas, quality);
    if (blob && blob.size <= MAX_SLIDE_BYTES) return blob;
  }
  const fallback = await canvasToJpeg(canvas, 0.78);
  if (!fallback) throw new Error('JPEG encoding failed');
  return fallback;
}

function canvasToJpeg(canvas: HTMLCanvasElement, quality: number): Promise<Blob | null> {
  return new Promise(resolve => canvas.toBlob(resolve, 'image/jpeg', quality));
}

export async function sourceJpeg(file: File, image: DecodedImage): Promise<Blob> {
  const { width, height } = image;
  let scale = Math.min(1, 2560 / Math.max(width, height), Math.sqrt(3200000 / (width * height)));
  if (scale === 1 && file.type === 'image/jpeg' && file.size <= 1048576) return file;
  const canvas = document.createElement('canvas');
  do {
    canvas.width = Math.max(1, Math.floor(width * scale));
    canvas.height = Math.max(1, Math.floor(height * scale));
    const ctx = canvas.getContext('2d');
    if (!ctx) break;
    ctx.drawImage(image.source, 0, 0, canvas.width, canvas.height);
    const blob = await canvasToJpeg(canvas, 0.94);
    if (!blob) break;
    if (blob.size <= 1048576) return blob;
    scale *= 0.8;
  } while (canvas.width > 1 || canvas.height > 1);
  throw new Error('JPEG encoding failed');
}
