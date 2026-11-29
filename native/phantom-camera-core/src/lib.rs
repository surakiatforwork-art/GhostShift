use std::{error::Error, fs::File, io::{BufReader, BufWriter, Write}, path::Path, time::Instant};
use fast_image_resize::{images::Image, PixelType, Resizer, ResizeOptions, ResizeAlg, FilterType};
use jpeg_decoder::{Decoder, PixelFormat};
use jpeg_encoder::{Encoder, ColorType};
type Result<T> = std::result::Result<T, Box<dyn Error>>;
const MAIN_EDGE: u32 = 1600;
const THUMB_EDGE: u32 = 512;

#[derive(Clone, Copy, Debug)]
struct Geometry { w: u32, h: u32, exif: u8, rotate: bool }
impl Geometry {
    fn new(w: u32, h: u32, exif: u8) -> Self {
        let exif = if (1..=8).contains(&exif) { exif } else { 1 };
        let rotate = if exif >= 5 { h > w } else { w > h };
        Self { w, h, exif, rotate }
    }
    fn exif_dims(self) -> (u32,u32) { if self.exif >= 5 {(self.h,self.w)} else {(self.w,self.h)} }
    fn dims(self) -> (u32,u32) { let (w,h)=self.exif_dims(); if self.rotate {(h,w)} else {(w,h)} }
    fn source(self, x:u32, y:u32) -> (u32,u32) {
        let (_,oh)=self.exif_dims();
        let (x,y)=if self.rotate {(y,oh-1-x)} else {(x,y)};
        let (w,h)=(self.w,self.h);
        match self.exif {
            2=>(w-1-x,y), 3=>(w-1-x,h-1-y), 4=>(x,h-1-y),
            5=>(y,x), 6=>(y,h-1-x), 7=>(w-1-y,h-1-x), 8=>(w-1-y,x),
            _=>(x,y),
        }
    }
    fn crop(self) -> Result<(u32,u32,u32,u32)> {
        let (w,h)=self.dims();
        let u=(w/3).min(h/4);
        if u==0 {return Err("image too small".into())}
        let (cw,ch)=(u*3,u*4);
        Ok(((w-cw)/2,(h-ch)/2,cw,ch))
    }
    fn crop_rgb(self, rgb:Vec<u8>) -> Result<Image<'static>> {
        if rgb.len()!=self.w as usize*self.h as usize*3 {return Err("unexpected RGB length".into())}
        let (x0,y0,w,h)=self.crop()?;
        if self.exif==1 && !self.rotate && w==self.w && h==self.h {
            return Ok(Image::from_vec_u8(w,h,rgb,PixelType::U8x3)?)
        }
        let mut out=vec![0u8;w as usize*h as usize*3];
        for y in 0..h {
            for x in 0..w {
                let (sx,sy)=self.source(x+x0,y+y0);
                let a=(sy as usize*self.w as usize+sx as usize)*3;
                let b=(y as usize*w as usize+x as usize)*3;
                out[b..b+3].copy_from_slice(&rgb[a..a+3]);
            }
        }
        Ok(Image::from_vec_u8(w,h,out,PixelType::U8x3)?)
    }
}
fn resize(mut src:Image<'static>, edge:u32) -> Result<Image<'static>> {
    let (w,h)=(src.width(),src.height());
    if h<=edge {return Ok(src)}
    let mut dst=Image::new(edge*3/4,edge,PixelType::U8x3);
    Resizer::new().resize(&src,&mut dst,&ResizeOptions::new().resize_alg(ResizeAlg::Convolution(FilterType::Bilinear)))?;
    Ok(dst)
}
fn write_jpeg(image:&Image<'_>, path:&Path, quality:u8) -> Result<()> {
    let mut out=BufWriter::new(File::create(path)?);
    Encoder::new(&mut out,quality).encode(image.buffer(),image.width() as u16,image.height() as u16,ColorType::Rgb)?;
    out.flush()?;
    Ok(())
}
#[derive(Debug)]
pub struct Stats { pub width:u32,pub height:u32,pub decoded_width:u32,pub decoded_height:u32,pub decode_ms:u64,pub transform_ms:u64,pub encode_ms:u64,pub thumb_ms:u64 }
pub fn process(source:&Path, main:&Path, thumb:Option<&Path>, exif:u8) -> Result<Stats> {
    if source==main || thumb.is_some_and(|t|t==source || t==main) {return Err("paths must be distinct".into())}
    let start=Instant::now();
    let mut decoder=Decoder::new(BufReader::new(File::open(source)?));
    decoder.set_max_decoding_buffer_size(96*1024*1024);
    decoder.read_info()?;
    let info=decoder.info().ok_or("missing JPEG info")?;
    let (w,h)=(info.width as u32,info.height as u32);
    if w==0 || h==0 || u64::from(w)*u64::from(h)>100_000_000 {return Err("invalid JPEG size".into())}
    let (_,_,_,ch)=Geometry::new(w,h,exif).crop()?;
    // IDCT downsampling: request both axes at a conservative scale so crop retains enough pixels.
    let factor=(MAIN_EDGE as f64/ch as f64).min(1.0);
    let req_w=(w as f64*factor).ceil() as u16;
    let req_h=(h as f64*factor).ceil() as u16;
    decoder.scale(req_w,req_h)?;
    let bytes=decoder.decode()?;
    let info=decoder.info().ok_or("missing decoded JPEG info")?;
    if decoder.icc_profile().is_some() {return Err("ICC profile requires Android color-managed fallback".into())}
    let (dw,dh)=(info.width as u32,info.height as u32);
    let rgb=match info.pixel_format {
        PixelFormat::RGB24=>bytes,
        PixelFormat::L8=>bytes.into_iter().flat_map(|p|[p,p,p]).collect(),
        _=>return Err("unsupported JPEG color format".into()),
    };
    let decode_ms=start.elapsed().as_millis() as u64;
    let t=Instant::now();
    let cropped=Geometry::new(dw,dh,exif).crop_rgb(rgb)?;
    let main_image=resize(cropped,MAIN_EDGE)?;
    let (width,height)=(main_image.width(),main_image.height());
    let transform_ms=t.elapsed().as_millis() as u64;
    let t=Instant::now();
    write_jpeg(&main_image,main,92)?;
    let encode_ms=t.elapsed().as_millis() as u64;
    let t=Instant::now();
    if let Some(path)=thumb { let small=resize(main_image,THUMB_EDGE)?; write_jpeg(&small,path,80)?; }
    Ok(Stats{width,height,decoded_width:dw,decoded_height:dh,decode_ms,transform_ms,encode_ms,thumb_ms:t.elapsed().as_millis() as u64})
}
#[cfg(target_os="android")]
mod android {
    use super::*;
    use jni::{JNIEnv,objects::{JObject,JString},sys::{jint,jintArray}};
    use std::ptr;
    #[no_mangle]
    pub extern "system" fn Java_com_phantom_camera_core_CaptureProcessor_nativeProcess(
        mut env:JNIEnv,_obj:JObject,source:JString,main:JString,thumb:JString,orientation:jint
    )->jintArray {
        let result=std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| -> Result<Stats> {
            let s:String=env.get_string(&source)?.into();
            let m:String=env.get_string(&main)?.into();
            let t:String=env.get_string(&thumb)?.into();
            process(Path::new(&s),Path::new(&m),if t.is_empty(){None}else{Some(Path::new(&t))},orientation as u8)
        }));
        match result {
            Ok(Ok(s))=>{
                let values=[s.width as i32,s.height as i32,s.decoded_width as i32,s.decoded_height as i32,s.decode_ms as i32,s.transform_ms as i32,s.encode_ms as i32,s.thumb_ms as i32];
                if let Ok(a)=env.new_int_array(values.len() as i32) {
                    if env.set_int_array_region(&a,0,&values).is_ok(){return a.into_raw()}
                }
            }, _=>{}
        }
        ptr::null_mut()
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test] fn all_exif_maps_are_bijective_and_in_bounds() {
        for o in 1..=8 {
            for (w,h) in [(12,16),(16,12)] {
                let g=Geometry::new(w,h,o);
                let (ow,oh)=g.dims();
                assert_eq!((ow,oh),(12,16));
                let mut seen=std::collections::HashSet::new();
                for y in 0..oh {for x in 0..ow { let p=g.source(x,y); assert!(p.0<w&&p.1<h); assert!(seen.insert(p)); }}
                assert_eq!(seen.len(),(w*h) as usize);
            }
        }
    }
    #[test] fn normal_portrait_never_mirrors() {
        let g=Geometry::new(12,16,1); assert_eq!(g.source(0,0),(0,0)); assert_eq!(g.source(11,0),(11,0));
    }
    #[test] fn orientation_six_is_clockwise() {
        let g=Geometry::new(16,12,6); assert_eq!(g.source(0,0),(0,11)); assert_eq!(g.source(11,0),(0,0));
    }
    #[test] fn end_to_end_jpeg_and_thumbnail() {
        let p=std::env::temp_dir().join(format!("phantom-core-test-{}",std::process::id()));
        std::fs::create_dir_all(&p).unwrap();
        let input=p.join("input.jpg"); let main=p.join("main.jpg"); let thumb=p.join("thumb.jpg");
        let (w,h)=(2400u32,3200u32);
        let mut pixels=vec![0u8; (w*h*3) as usize];
        for y in 0..h {for x in 0..w {let i=((y*w+x)*3)as usize;pixels[i]=if x<w/2 {230}else{20};pixels[i+1]=40;pixels[i+2]=if x<w/2 {20}else{230};}}
        Encoder::new(File::create(&input).unwrap(),95).encode(&pixels,w as u16,h as u16,ColorType::Rgb).unwrap();
        let s=process(&input,&main,Some(&thumb),1).unwrap();
        assert_eq!((s.width,s.height),(1200,1600)); assert!(s.decoded_height<h);
        let mut d=Decoder::new(File::open(&main).unwrap());let rgb=d.decode().unwrap();
        let i=(800*1200+100)*3;assert!(rgb[i]>rgb[i+2]+100);
        let j=(800*1200+1100)*3;assert!(rgb[j+2]>rgb[j]+100);
        let mut d=Decoder::new(File::open(&thumb).unwrap());d.read_info().unwrap();let t=d.info().unwrap();assert_eq!((t.width,t.height),(384,512));
        std::fs::remove_dir_all(p).unwrap();
    }
}
