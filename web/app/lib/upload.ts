import { api, unwrap } from './api';

export async function uploadPicture(file: File) {
  if (!['image/jpeg', 'image/png'].includes(file.type)) throw new Error('Use a JPEG or PNG picture.');
  if (file.size > 5 * 1024 * 1024) throw new Error('Use a picture smaller than 5 MB.');
  return unwrap(api.POST('/uploads', { body: (await file.arrayBuffer()) as unknown as string, headers: { 'Content-Type': file.type }, bodySerializer: (b) => b }));
}
