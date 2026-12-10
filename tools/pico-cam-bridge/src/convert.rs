//! Pixel helpers. All buffers are tightly packed.
//!
//! NV12 = full-size Y plane, then a half-height plane of interleaved U,V.
//! YUY2 = packed 4:2:2, `Y0 U Y1 V` per pixel pair.

/// Bytes in one tightly packed NV12 frame.
pub fn nv12_size(width: u32, height: u32) -> usize {
    let (w, h) = (width as usize, height as usize);
    w * h + w * (h / 2)
}

/// Nearest-neighbour resize of an NV12 frame. Width and height must be even.
pub fn scale_nv12(src: &[u8], sw: u32, sh: u32, dst: &mut [u8], dw: u32, dh: u32) {
    let (sw, sh, dw, dh) = (sw as usize, sh as usize, dw as usize, dh as usize);
    debug_assert!(src.len() >= sw * sh * 3 / 2 && dst.len() >= dw * dh * 3 / 2);

    // Luma.
    for y in 0..dh {
        let sy = y * sh / dh;
        let srow = &src[sy * sw..sy * sw + sw];
        let drow = &mut dst[y * dw..y * dw + dw];
        for (x, d) in drow.iter_mut().enumerate() {
            *d = srow[x * sw / dw];
        }
    }

    // Chroma: (w/2) x (h/2) samples of 2 bytes each.
    let (scw, sch, dcw, dch) = (sw / 2, sh / 2, dw / 2, dh / 2);
    let (s_uv, d_uv) = (&src[sw * sh..], &mut dst[dw * dh..]);
    for y in 0..dch {
        let sy = y * sch / dch;
        for x in 0..dcw {
            let sx = x * scw / dcw;
            let s = sy * sw + sx * 2;
            let d = y * dw + x * 2;
            d_uv[d] = s_uv[s];
            d_uv[d + 1] = s_uv[s + 1];
        }
    }
}

/// NV12 -> YUY2 at the same size. `dst` must hold `width * height * 2` bytes.
pub fn nv12_to_yuy2(src: &[u8], width: u32, height: u32, dst: &mut [u8]) {
    let (w, h) = (width as usize, height as usize);
    let (y_plane, uv_plane) = src.split_at(w * h);
    for row in 0..h {
        let y_row = &y_plane[row * w..row * w + w];
        let uv_row = &uv_plane[(row / 2) * w..(row / 2) * w + w];
        let out = &mut dst[row * w * 2..row * w * 2 + w * 2];
        for pair in 0..w / 2 {
            let o = pair * 4;
            out[o] = y_row[pair * 2];
            out[o + 1] = uv_row[pair * 2];
            out[o + 2] = y_row[pair * 2 + 1];
            out[o + 3] = uv_row[pair * 2 + 1];
        }
    }
}

/// NV12 -> I420 (planar Y, U, V) at the same size.
pub fn nv12_to_i420(src: &[u8], width: u32, height: u32, dst: &mut [u8]) {
    let (w, h) = (width as usize, height as usize);
    let (y_plane, uv_plane) = src.split_at(w * h);
    dst[..w * h].copy_from_slice(y_plane);
    let chroma = (w / 2) * (h / 2);
    let (u, v) = dst[w * h..].split_at_mut(chroma);
    for (i, uv) in uv_plane[..chroma * 2].chunks_exact(2).enumerate() {
        u[i] = uv[0];
        v[i] = uv[1];
    }
}

/// Planar I420 with arbitrary row strides (decoder output) -> tight NV12.
#[allow(clippy::too_many_arguments)]
pub fn i420_strided_to_nv12(y: &[u8], u: &[u8], v: &[u8], y_stride: usize, u_stride: usize, v_stride: usize, width: u32, height: u32, dst: &mut [u8]) {
    let (w, h) = (width as usize, height as usize);
    for row in 0..h {
        dst[row * w..row * w + w].copy_from_slice(&y[row * y_stride..row * y_stride + w]);
    }
    let uv = &mut dst[w * h..];
    for row in 0..h / 2 {
        let (u_row, v_row) = (&u[row * u_stride..], &v[row * v_stride..]);
        let out = &mut uv[row * w..row * w + w];
        for x in 0..w / 2 {
            out[x * 2] = u_row[x];
            out[x * 2 + 1] = v_row[x];
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn frame(w: u32, h: u32) -> Vec<u8> {
        (0..nv12_size(w, h)).map(|i| (i % 251) as u8).collect()
    }

    #[test]
    fn scale_identity_is_copy() {
        let src = frame(8, 4);
        let mut dst = vec![0; nv12_size(8, 4)];
        scale_nv12(&src, 8, 4, &mut dst, 8, 4);
        assert_eq!(src, dst);
    }

    #[test]
    fn scale_down_picks_nearest() {
        let src = frame(8, 4);
        let mut dst = vec![0; nv12_size(4, 2)];
        scale_nv12(&src, 8, 4, &mut dst, 4, 2);
        // Luma row 0 takes source columns 0,2,4,6 of row 0; row 1 takes row 2.
        assert_eq!(&dst[..4], &[src[0], src[2], src[4], src[6]]);
        assert_eq!(&dst[4..8], &[src[16], src[18], src[20], src[22]]);
        // Chroma 2x1 samples from the 4x2 source chroma, row 0, cols 0 and 2.
        let s_uv = &src[32..];
        assert_eq!(&dst[8..12], &[s_uv[0], s_uv[1], s_uv[4], s_uv[5]]);
    }

    #[test]
    fn yuy2_layout() {
        // 2x2 frame: Y = 10 11 / 12 13, UV = 100 200.
        let src = [10, 11, 12, 13, 100, 200];
        let mut dst = [0; 8];
        nv12_to_yuy2(&src, 2, 2, &mut dst);
        assert_eq!(dst, [10, 100, 11, 200, 12, 100, 13, 200]);
    }

    #[test]
    fn strided_i420_to_nv12() {
        // 2x2 image, Y stride 4, chroma stride 3 (padding bytes = 99).
        let y = [1, 2, 99, 99, 3, 4, 99, 99];
        let u = [50, 99, 99];
        let v = [60, 99, 99];
        let mut dst = [0; 6];
        i420_strided_to_nv12(&y, &u, &v, 4, 3, 3, 2, 2, &mut dst);
        assert_eq!(dst, [1, 2, 3, 4, 50, 60]);
    }

    #[test]
    fn i420_layout() {
        let src = [1, 2, 3, 4, 50, 60];
        let mut dst = [0; 6];
        nv12_to_i420(&src, 2, 2, &mut dst);
        assert_eq!(dst, [1, 2, 3, 4, 50, 60]);
    }
}
