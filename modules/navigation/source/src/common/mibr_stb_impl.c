/* SPDX-License-Identifier: GPL-3.0-or-later
 * The one translation unit that instantiates the vendored public-domain stb headers
 * (third_party/stb): PNG and JPEG decoding only, PNG encoding, no stdio, no floating point paths.
 * Compiled with warnings off (third-party code).
 */
#define STBI_ONLY_PNG
#define STBI_ONLY_JPEG
#define STBI_NO_STDIO
#define STBI_NO_LINEAR
#define STBI_NO_HDR
#define STBI_NO_THREAD_LOCALS
#define STBI_ASSERT(x) ((void)0)
#define STB_IMAGE_IMPLEMENTATION
#include "stb/stb_image.h"

#define STBI_WRITE_NO_STDIO
#define STBIW_ASSERT(x) ((void)0)
#define STB_IMAGE_WRITE_IMPLEMENTATION
#include "stb/stb_image_write.h"
