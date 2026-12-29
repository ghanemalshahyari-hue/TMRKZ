import { useState, type InputHTMLAttributes } from 'react';
import { Icon } from './ui';

/** Choosing a file, in Arabic: the browser's own box speaks the language of the computer («Choose Files, No file chosen»). */
export function FilePick({ onChange, multiple, disabled, ...rest }: Omit<InputHTMLAttributes<HTMLInputElement>, 'type'>) {
  const [names, setNames] = useState<string[]>([]);
  return (
    <span className={'file-pick' + (disabled ? ' off' : '')}>
      <input {...rest} type="file" multiple={multiple} disabled={disabled}
        onChange={(e) => (setNames([...(e.target.files ?? [])].map((f) => f.name)), onChange?.(e))} />
      <span className="file-pick-btn" aria-hidden><Icon name="file" /> {multiple ? 'اختيار ملفات' : 'اختيار ملف'}</span>
      <span className="file-pick-name">{names.length === 0 ? 'لم يُختر ملف' : names.length === 1 ? <bdi>{names[0]}</bdi> : names.length + ' ملفات'}</span>
    </span>
  );
}
