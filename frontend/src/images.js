export async function prepareJpeg(file) {
  if(file.size>15*1024*1024) throw new Error('原图超过 15 MB，请裁剪后重新选择。');
  const url=URL.createObjectURL(file);
  try {
    const image=new Image();
    image.src=url;
    try { await image.decode(); }
    catch { throw new Error('无法读取图片，请重新拍摄或选择 JPG、PNG。'); }
    const scale=Math.min(1,1800/Math.max(image.naturalWidth,image.naturalHeight));
    const canvas=document.createElement('canvas');
    canvas.width=Math.max(1,Math.round(image.naturalWidth*scale));
    canvas.height=Math.max(1,Math.round(image.naturalHeight*scale));
    const context=canvas.getContext('2d',{alpha:false});
    context.fillStyle='#fff';
    context.fillRect(0,0,canvas.width,canvas.height);
    context.drawImage(image,0,0,canvas.width,canvas.height);
    const encoded=await new Promise(resolve=>canvas.toBlob(resolve,'image/jpeg',.9));
    if(!encoded || encoded.size>5*1024*1024) throw new Error('照片过大，请裁剪后重新选择。');
    return encoded;
  } finally { URL.revokeObjectURL(url); }
}
