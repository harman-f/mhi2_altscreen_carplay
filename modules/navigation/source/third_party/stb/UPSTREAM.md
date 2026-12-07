# Upstream component notice

`stb_image.h` (v2.34) and `stb_image_write.h` (v1.19) are unmodified copies from
[`nothings/stb`](https://github.com/nothings/stb) (Sean Barrett), obtained from the repository's
default branch. Each file carries its dual license (MIT or public domain/Unlicense) at its end.

| File | SHA-256 |
| --- | --- |
| `stb_image.h` | `dfc2aadda6295f67f677587773f25e5bf8c8ad427ed0db7c518525c91e72e020` |
| `stb_image_write.h` | `5d89edc8bffd848f3e138b2a1dbec67aadbed591894bde16ade7c83dc233af9b` |

They are instantiated only in `src/common/mibr_stb_impl.c` (PNG and JPEG decoding, PNG encoding,
no stdio, no thread-local storage, no HDR/linear paths) and used by `src/common/mibr_cover.c`.
