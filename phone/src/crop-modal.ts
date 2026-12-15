import type { Strings } from './i18n';
import { clampCrop, defaultCropFor, drawSlideToCanvas, type CropFit, type CropState, type DecodedImage } from './photos';

export class CropModal {
  private readonly dialog: HTMLDialogElement;
  private readonly canvas: HTMLCanvasElement;
  private readonly zoomInput: HTMLInputElement;
  private readonly zoomValue: HTMLElement;
  private readonly fitButtons: Record<CropFit, HTMLButtonElement>;
  private readonly resetBtn: HTMLButtonElement;
  private readonly cancelBtn: HTMLButtonElement;
  private readonly applyBtn: HTMLButtonElement;

  private activeImage: DecodedImage | null = null;
  private state: CropState = { fit: 'cover', zoom: 1, panX: 0, panY: 0 };
  private resolver: ((result: CropState | null) => void) | null = null;
  private dragStart: { x: number; y: number; panX: number; panY: number } | null = null;

  constructor() {
    this.dialog = document.getElementById('crop-modal') as HTMLDialogElement;
    this.canvas = document.getElementById('crop-canvas') as HTMLCanvasElement;
    this.zoomInput = document.getElementById('crop-zoom') as HTMLInputElement;
    this.zoomValue = document.getElementById('crop-zoom-value') as HTMLElement;
    this.fitButtons = {
      cover: document.getElementById('crop-fit-cover') as HTMLButtonElement,
      blur: document.getElementById('crop-fit-blur') as HTMLButtonElement,
      black: document.getElementById('crop-fit-black') as HTMLButtonElement,
    };
    this.resetBtn = document.getElementById('crop-reset') as HTMLButtonElement;
    this.cancelBtn = document.getElementById('crop-cancel') as HTMLButtonElement;
    this.applyBtn = document.getElementById('crop-apply') as HTMLButtonElement;

    this.bindEvents();
  }

  applyStrings(s: Strings): void {
    (document.getElementById('crop-title') as HTMLElement).textContent = s.cropTitle;
    (document.getElementById('crop-hint') as HTMLElement).textContent = s.cropHint;
    this.fitButtons.cover.textContent = s.cropFitCover;
    this.fitButtons.blur.textContent = s.cropFitBlur;
    this.fitButtons.black.textContent = s.cropFitBlack;
    (document.getElementById('crop-zoom-text') as HTMLElement).textContent = s.cropZoom;
    this.resetBtn.textContent = s.cropReset;
    this.cancelBtn.textContent = s.cancel;
    this.applyBtn.textContent = s.cropApply;
  }

  open(image: DecodedImage, initial?: CropState): Promise<CropState | null> {
    this.activeImage = image;
    this.state = clampCrop(initial || defaultCropFor(image.width, image.height));
    this.syncControls();
    this.render();
    if (!this.dialog.open) {
      this.dialog.showModal();
    }
    return new Promise<CropState | null>(resolve => {
      this.resolver = resolve;
    });
  }

  private finish(result: CropState | null): void {
    const resolve = this.resolver;
    this.resolver = null;
    this.activeImage = null;
    this.dragStart = null;
    if (this.dialog.open) {
      this.dialog.close();
    }
    if (resolve) resolve(result);
  }

  private syncControls(): void {
    this.zoomInput.value = String(this.state.zoom);
    this.zoomValue.textContent = `${this.state.zoom.toFixed(1)}×`;
    (['cover', 'blur', 'black'] as CropFit[]).forEach(fit => {
      this.fitButtons[fit].dataset.active = String(this.state.fit === fit);
    });
  }

  private render(): void {
    if (!this.activeImage) return;
    drawSlideToCanvas(this.canvas, [this.activeImage], this.state);
  }

  private bindEvents(): void {
    (['cover', 'blur', 'black'] as CropFit[]).forEach(fit => {
      this.fitButtons[fit].onclick = () => {
        this.state = clampCrop({ ...this.state, fit });
        this.syncControls();
        this.render();
      };
    });

    this.zoomInput.oninput = () => {
      this.state = clampCrop({ ...this.state, zoom: Number(this.zoomInput.value) });
      this.syncControls();
      this.render();
    };

    this.resetBtn.onclick = () => {
      if (!this.activeImage) return;
      this.state = defaultCropFor(this.activeImage.width, this.activeImage.height);
      this.syncControls();
      this.render();
    };

    this.cancelBtn.onclick = () => this.finish(null);
    this.applyBtn.onclick = () => this.finish(clampCrop(this.state));
    this.dialog.addEventListener('cancel', event => {
      event.preventDefault();
      this.finish(null);
    });

    this.canvas.addEventListener('pointerdown', event => {
      this.canvas.setPointerCapture(event.pointerId);
      this.dragStart = {
        x: event.clientX,
        y: event.clientY,
        panX: this.state.panX,
        panY: this.state.panY,
      };
    });

    this.canvas.addEventListener('pointermove', event => {
      if (!this.dragStart) return;
      const rect = this.canvas.getBoundingClientRect();
      if (!rect.width || !rect.height) return;
      const dx = (event.clientX - this.dragStart.x) / (rect.width * 0.5);
      const dy = (event.clientY - this.dragStart.y) / (rect.height * 0.5);
      this.state = clampCrop({
        ...this.state,
        panX: this.dragStart.panX - dx,
        panY: this.dragStart.panY - dy,
      });
      this.render();
    });

    const endDrag = () => {
      this.dragStart = null;
    };
    this.canvas.addEventListener('pointerup', endDrag);
    this.canvas.addEventListener('pointercancel', endDrag);
  }
}
