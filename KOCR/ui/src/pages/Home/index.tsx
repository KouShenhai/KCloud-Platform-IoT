import { getIntl } from '@@/exports';
import React from 'react';
import './index.less';

const t = (id: string, values?: Record<string, any>) => {
	return getIntl().formatMessage({ id }, values);
};

const HomePage: React.FC = () => {
	return (
		<>

		</>
	);
};

export default HomePage;
