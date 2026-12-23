# CuevaReader
A small open source vibe-coded adfree epub reader

## Reading modes

The voice reader extracts text from EPUB, PDF and DOCX files. The separate visual
reader displays EPUB and PDF files, including image-only books, without requiring
a voice engine. Open it from the main screen or from a supported book after text
extraction fails. Switching between voice and visual views synchronizes their reading
positions when the visible page has extractable text. Pages without extractable
text keep their visual position independently.

Visual EPUB uses Readium and does not support DRM-protected books. Visual PDF uses
Android's PDF renderer and supports files up to 100 MB. Neither mode performs OCR.
Visual DOCX support is not yet available.

Visual EPUB and PDF views can also play or pause extracted text from the visible
page. Turning a page moves the voice position without starting paused playback.
EPUB positioning may be approximate when the visible text cannot be identified.
Voice progress inside a paragraph depends on support from the selected voice engine. Image-only pages
without extractable text cannot be read aloud without OCR.

During playback, the current sentence is highlighted, when it can be located, in
visual EPUB and PDF views. Some voice engines do not report
word positions; in that case the current text block is highlighted instead. PDF
highlights require extractable text with usable coordinates and are unavailable on
rotated pages. Extracting PDF coordinates runs in the background and is cached per
page; its performance impact depends on the document and device.
