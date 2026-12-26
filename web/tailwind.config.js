/** @type {import('tailwindcss').Config} */
export default {
  content: ['./index.html', './src/**/*.{js,jsx}'],
  theme: {
    extend: {
      borderRadius: { '2xl': '16px' },
      colors: {
        primary: 'rgb(var(--primary) / <alpha-value>)',
        'primary-container': 'var(--primary-container)',
        surface: 'var(--surface)',
        'on-surface': 'var(--on-surface)',
        card: 'var(--surface-container)',
        summary: 'var(--summary)',
        divider: 'var(--divider)',
        pressed: 'var(--pressed)',
        selected: 'var(--selected)',
        error: 'var(--error)',
      },
      fontSize: {
        headline: ['1.625rem', '1.3'],
        title: ['1.25rem', '1.4'],
        main: ['1.0625rem', '1.35'],
        hint: ['0.9375rem', '1.4'],
      },
      boxShadow: {
        toolbar: '0 2px 10px rgb(0 0 0 / 0.10)',
        popup: '0 6px 28px rgb(0 0 0 / 0.16)',
      },
    },
  },
  plugins: [],
}
